package tech.wenisch.kairos.service;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceFavicon;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.ResourceFaviconRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fetches and caches the favicons of HTTP and HTTPS resources, at most once per configured interval. */
@Service
@RequiredArgsConstructor
@Slf4j
public class FaviconService {

    private static final int MAX_PAGE_BYTES = 512 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_CANDIDATES = 5;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern LINK_TAG = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE =
            Pattern.compile("([a-zA-Z-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");

    private final ResourceFaviconRepository repository;
    private final ResourceTypeConfigRepository configRepository;
    private final AuthService authService;
    private final ApplicationTimeService applicationTimeService;

    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor executor = createExecutor();

    public record Settings(boolean enabled, int refreshIntervalMinutes, boolean followUrlVisibility) {
    }

    private record Fetched(int status, URI uri, byte[] body) {
    }

    public Settings getSettings() {
        return configRepository.findAll().stream()
                .findFirst()
                .map(config -> new Settings(config.isFaviconEnabled(),
                        Math.max(1, config.getFaviconRefreshIntervalMinutes()),
                        config.isFaviconFollowUrlVisibility()))
                .orElseGet(() -> {
                    ResourceTypeConfig defaults = ResourceTypeConfig.builder().build();
                    return new Settings(defaults.isFaviconEnabled(),
                            defaults.getFaviconRefreshIntervalMinutes(),
                            defaults.isFaviconFollowUrlVisibility());
                });
    }

    /** Resource id to icon version, for every resource that currently has an icon to show. */
    public Map<Long, Long> findVersions() {
        Map<Long, Long> versions = new HashMap<>();
        repository.findVersions().forEach(version -> versions.put(
                version.getResourceId(), applicationTimeService.toEpochSeconds(version.getFetchedAt())));
        return versions;
    }

    public Optional<ResourceFavicon> findIcon(MonitoredResource resource) {
        return repository.findByResourceId(resource.getId())
                .filter(icon -> icon.getContent() != null && resource.getTarget().equals(icon.getTarget()));
    }

    /**
     * Refreshes the icon in the background if it is due. Never throws.
     *
     * @param clientFactory creates a client for one URL; it must not follow redirects
     */
    public void refreshIfDue(MonitoredResource resource, Function<URI, HttpClient> clientFactory) {
        if (resource.getId() == null || !isEligible(resource) || !inFlight.add(resource.getId())) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    refresh(resource, clientFactory);
                } catch (Exception ex) {
                    log.warn("Unable to update favicon of {}: {}", resource.getTarget(), ex.getMessage());
                } finally {
                    inFlight.remove(resource.getId());
                }
            });
        } catch (RejectedExecutionException ex) {
            inFlight.remove(resource.getId());
            log.debug("Favicon queue is full, skipping {}", resource.getTarget());
        }
    }

    void refresh(MonitoredResource resource, Function<URI, HttpClient> clientFactory) {
        Settings settings = getSettings();
        if (!settings.enabled() || !isEligible(resource)) {
            return;
        }
        LocalDateTime now = applicationTimeService.now();
        ResourceFavicon entry = repository.findByResourceId(resource.getId())
                .orElseGet(() -> ResourceFavicon.builder().resource(resource).build());
        boolean sameTarget = resource.getTarget().equals(entry.getTarget());
        if (sameTarget && entry.getAttemptedAt().plusMinutes(settings.refreshIntervalMinutes()).isAfter(now)) {
            return;
        }
        if (!sameTarget) {
            entry.setTarget(resource.getTarget());
            entry.setContent(null);
            entry.setContentType(null);
            entry.setFetchedAt(null);
        }
        entry.setAttemptedAt(now);
        // Saved before fetching so that failures are throttled as well.
        entry = repository.save(entry);

        try {
            if (fetchInto(entry, URI.create(resource.getTarget()), clientFactory)) {
                repository.save(entry);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.debug("Favicon of {} unavailable: {}", resource.getTarget(), ex.getMessage());
        }
    }

    /** Returns true if the entry changed. Transient errors keep the previous icon. */
    private boolean fetchInto(ResourceFavicon entry, URI target, Function<URI, HttpClient> clientFactory)
            throws Exception {
        Fetched page = get(target, target, clientFactory, MAX_PAGE_BYTES);
        boolean pageOk = page.status() / 100 == 2;
        List<URI> candidates = iconCandidates(page, pageOk);

        boolean transientError = false;
        for (URI candidate : candidates) {
            try {
                // Large raster icons are common (some sites serve megabyte-sized PNGs); they are downscaled below.
                Fetched icon = get(candidate, target, clientFactory, MAX_DOWNLOAD_BYTES + 1);
                if (icon.status() / 100 == 2) {
                    byte[] body = icon.body();
                    String type = body.length <= MAX_DOWNLOAD_BYTES ? detectImageType(body) : null;
                    if (type != null && body.length > ResourceFavicon.MAX_BYTES) {
                        body = shrink(body, type);
                    }
                    if (type != null && body != null && body.length <= ResourceFavicon.MAX_BYTES) {
                        if (body != icon.body()) {
                            type = "image/png";
                        }
                        entry.setContent(body);
                        entry.setContentType(type);
                        entry.setFetchedAt(applicationTimeService.now());
                        return true;
                    }
                } else if (icon.status() != 404 && icon.status() != 410) {
                    transientError = true;
                }
            } catch (InterruptedException ex) {
                throw ex;
            } catch (Exception ex) {
                transientError = true;
                log.debug("Favicon candidate {} failed: {}", candidate, ex.getMessage());
            }
        }

        if (pageOk && !transientError && entry.getContent() != null) {
            entry.setContent(null);
            entry.setContentType(null);
            entry.setFetchedAt(null);
            return true;
        }
        return false;
    }

    private static List<URI> iconCandidates(Fetched page, boolean pageOk) {
        List<URI> icons = new ArrayList<>();
        List<URI> touchIcons = new ArrayList<>();
        if (pageOk) {
            String html = COMMENT.matcher(new String(page.body(), StandardCharsets.UTF_8)).replaceAll("");
            Matcher tags = LINK_TAG.matcher(html);
            while (tags.find()) {
                Map<String, String> attributes = new HashMap<>();
                Matcher matcher = ATTRIBUTE.matcher(tags.group());
                while (matcher.find()) {
                    String value = matcher.group(2) != null ? matcher.group(2)
                            : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
                    attributes.putIfAbsent(matcher.group(1).toLowerCase(Locale.ROOT), value);
                }
                String href = attributes.get("href");
                List<String> rel = List.of(attributes.getOrDefault("rel", "").toLowerCase(Locale.ROOT).split("\\s+"));
                boolean icon = rel.contains("icon");
                if (href == null || href.isBlank() || !(icon || rel.contains("apple-touch-icon"))) {
                    continue;
                }
                try {
                    (icon ? icons : touchIcons).add(page.uri().resolve(href.trim().replace("&amp;", "&")));
                } catch (IllegalArgumentException ex) {
                    log.debug("Ignoring invalid favicon link {}", href);
                }
            }
        }
        Set<URI> candidates = new LinkedHashSet<>(icons);
        candidates.addAll(touchIcons);
        List<URI> result = new ArrayList<>(candidates.stream()
                .filter(uri -> isAllowed(uri, page.uri()))
                .limit(MAX_CANDIDATES)
                .toList());
        URI fallback = page.uri().resolve("/favicon.ico");
        if (!result.contains(fallback)) {
            result.add(fallback);
        }
        return result;
    }

    /** GET that follows HTTPS redirects itself, so credentials never leave the target's own host. */
    private Fetched get(URI uri, URI target, Function<URI, HttpClient> clientFactory, int limit) throws Exception {
        URI current = uri;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!isAllowed(current, target) || current.getHost() == null) {
                throw new IllegalArgumentException("URL not allowed for favicon fetching: " + current);
            }
            // Some sites reject the default Java user agent.
            HttpRequest.Builder request = HttpRequest.newBuilder().uri(current).timeout(TIMEOUT)
                    .header("User-Agent", "Kairos").GET();
            if (current.getAuthority().equalsIgnoreCase(target.getAuthority())) {
                authService.findMatchingAuth(current.toString(), "HTTP").ifPresent(auth -> {
                    String credentials = auth.getUsername() + ":" + auth.getPassword();
                    request.header("Authorization",
                            "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes()));
                });
            }
            try (HttpClient client = clientFactory.apply(current)) {
                CompletableFuture<HttpResponse<byte[]>> pending =
                        client.sendAsync(request.build(), info -> new LimitedBody(limit));
                HttpResponse<byte[]> response;
                try {
                    // Bounds the whole exchange, including a slowly trickling body.
                    response = pending.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                } catch (TimeoutException | InterruptedException | ExecutionException ex) {
                    pending.cancel(true);
                    client.shutdownNow();
                    throw ex;
                }
                Optional<String> location = response.headers().firstValue("Location");
                if (response.statusCode() / 100 == 3 && location.isPresent()) {
                    current = current.resolve(location.get());
                    continue;
                }
                return new Fetched(response.statusCode(), current, response.body());
            }
        }
        throw new IllegalStateException("Too many redirects: " + uri);
    }

    /** Icons are shown at 16 px; this leaves room for high-density screens. */
    private static final int SHRUNK_SIZE = 64;

    /** Scales a PNG, JPEG or GIF that is too big down to a small PNG; null if that is not possible (e.g. SVG, ICO). */
    static byte[] shrink(byte[] data, String type) {
        if (!"image/png".equals(type) && !"image/jpeg".equals(type) && !"image/gif".equals(type)) {
            return null;
        }
        try {
            java.awt.image.BufferedImage source = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(data));
            if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
                return null;
            }
            double scale = Math.min(1.0, (double) SHRUNK_SIZE / Math.max(source.getWidth(), source.getHeight()));
            int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
            int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
            java.awt.image.BufferedImage current = source;
            // Halve repeatedly before the final step; a single large jump looks jagged.
            while (current.getWidth() / 2 >= width && current.getHeight() / 2 >= height) {
                current = resample(current, current.getWidth() / 2, current.getHeight() / 2);
            }
            current = resample(current, width, height);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            return javax.imageio.ImageIO.write(current, "png", out) ? out.toByteArray() : null;
        } catch (Exception | LinkageError ex) {
            log.debug("Unable to downscale favicon: {}", ex.getMessage());
            return null;
        }
    }

    private static java.awt.image.BufferedImage resample(java.awt.image.BufferedImage image, int width, int height) {
        java.awt.image.BufferedImage target = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    /** Determines the image type from the bytes; server headers are not trusted. */
    static String detectImageType(byte[] data) {
        if (startsWith(data, 0, 0x89, 'P', 'N', 'G')) {
            return "image/png";
        }
        if (startsWith(data, 0, 0, 0, 1, 0)) {
            return "image/x-icon";
        }
        if (startsWith(data, 0, 'G', 'I', 'F', '8')) {
            return "image/gif";
        }
        if (startsWith(data, 0, 0xFF, 0xD8, 0xFF)) {
            return "image/jpeg";
        }
        if (startsWith(data, 0, 'R', 'I', 'F', 'F') && startsWith(data, 8, 'W', 'E', 'B', 'P')) {
            return "image/webp";
        }
        String text = new String(data, 0, Math.min(data.length, 4096), StandardCharsets.UTF_8)
                .replace("\uFEFF", "").stripLeading();
        // Skip the XML declaration, comments and doctype in front of the root element.
        while (text.startsWith("<?") || text.startsWith("<!")) {
            String end = text.startsWith("<!--") ? "-->" : ">";
            int index = text.indexOf(end);
            if (index < 0) {
                return null;
            }
            text = text.substring(index + end.length()).stripLeading();
        }
        return text.startsWith("<svg") ? "image/svg+xml" : null;
    }

    private static boolean startsWith(byte[] data, int offset, int... magic) {
        if (data.length < offset + magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((data[offset + i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isEligible(MonitoredResource resource) {
        String target = resource.getTarget();
        return resource.getResourceType() == ResourceType.HTTP && target != null
                && (target.regionMatches(true, 0, "https://", 0, 8) || target.regionMatches(true, 0, "http://", 0, 7));
    }

    /** HTTPS is always fine; plain HTTP only when the monitored target itself is plain HTTP (e.g. localhost or an intranet). */
    private static boolean isAllowed(URI uri, URI target) {
        return isHttps(uri) || ("http".equalsIgnoreCase(uri.getScheme()) && !isHttps(target));
    }

    private static boolean isHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme());
    }

    private static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024;

    private static ThreadPoolExecutor createExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(500),
                Thread.ofPlatform().daemon().name("favicon-", 0).factory());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** Collects at most {@code limit} bytes and then stops reading. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final int limit;
        private Flow.Subscription subscription;

        private LimitedBody(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription newSubscription) {
            subscription = newSubscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer item : items) {
                byte[] chunk = new byte[Math.min(item.remaining(), limit - buffer.size())];
                item.get(chunk);
                buffer.writeBytes(chunk);
            }
            if (buffer.size() >= limit) {
                // Complete first: cancelling an HTTP/2 stream otherwise fails the whole response.
                result.complete(buffer.toByteArray());
                subscription.cancel();
            }
        }

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(buffer.toByteArray());
        }
    }
}
