package tech.wenisch.kairos.service;

import tech.wenisch.kairos.dto.InstantCheckExecutionResult;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceTypeAuth;
import tech.wenisch.kairos.repository.CheckResultRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.Authenticator;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

@Service
@RequiredArgsConstructor
@Slf4j
public class HttpCheckService {

    private static final int MAX_PROBE_REDIRECTS = 5;
    private static final Set<Integer> REDIRECT_STATUS_CODES = Set.of(301, 302, 303, 307, 308);

    private final CheckResultRepository checkResultRepository;
    private final AuthService authService;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final OutageService outageService;
    private final ProxySettingsService proxySettingsService;
    private final TrustedCertificateService trustedCertificateService;
    private final MetricsService metricsService;
    private final ApplicationTimeService applicationTimeService;
    private final CertificateInspectionService certificateInspectionService;
    private final FaviconService faviconService;

    /**
     * One-off check of a URL. Redirects are followed one hop at a time, and only to targets that
     * {@code redirectAllowed} accepts.
     */
    public InstantCheckExecutionResult probe(String target, boolean skipTls, boolean useStoredAuth,
                                             Predicate<URI> redirectAllowed) {
        String url = target == null ? "" : target.trim();
        long checkStartedNanos = System.nanoTime();
        try {
            URI uri = URI.create(url);
            HttpResponse<String> response;
            for (int redirects = 0; ; redirects++) {
                HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                        .uri(uri)
                        .timeout(Duration.ofSeconds(15))
                        .GET();

                if (useStoredAuth) {
                    authService.findMatchingAuth(uri.toString(), "HTTP").ifPresent(auth -> {
                        String credentials = auth.getUsername() + ":" + auth.getPassword();
                        String encoded = Base64.getEncoder().encodeToString(credentials.getBytes());
                        requestBuilder.header("Authorization", "Basic " + encoded);
                    });
                }

                response = getHttpClient(uri.toString(), skipTls)
                        .send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());

                URI next = redirectTarget(uri, response);
                if (next == null || redirects == MAX_PROBE_REDIRECTS) {
                    break;
                }
                if (!redirectAllowed.test(next)) {
                    return InstantCheckExecutionResult.builder()
                            .status(CheckStatus.NOT_AVAILABLE)
                            .message("HTTP " + response.statusCode()
                                    + " redirects to a target outside the allowed domain rules")
                            .errorCode(String.valueOf(response.statusCode()))
                            .latencyMs(elapsedMillis(checkStartedNanos))
                            .build();
                }
                uri = next;
            }
            int statusCode = response.statusCode();

            CheckStatus status = statusCode >= 200 && statusCode < 300
                    ? CheckStatus.AVAILABLE
                    : CheckStatus.NOT_AVAILABLE;

                String responseMessage = statusCode >= 200 && statusCode < 300
                    ? "HTTP " + statusCode
                    : formatInstantHttpErrorMessage(statusCode, response.body());

            return InstantCheckExecutionResult.builder()
                    .status(status)
                    .message(responseMessage)
                    .errorCode(String.valueOf(statusCode))
                    .latencyMs(elapsedMillis(checkStartedNanos))
                    .build();
        } catch (Exception e) {
            String errorDetails = formatExceptionDetails(e, url);
            String errorCode = resolveConnectionErrorCode(e, url);
            return InstantCheckExecutionResult.builder()
                    .status(CheckFailureClassifier.resolveStatus(e))
                .message(errorDetails)
                    .errorCode(errorCode)
                    .latencyMs(elapsedMillis(checkStartedNanos))
                    .build();
        }
    }

    public CheckResult check(MonitoredResource resource) {
        String url = resource.getTarget();
        long checkStartedNanos = System.nanoTime();
        LatencyMetrics phaseLatency = new LatencyMetrics(null, null, null);
        try {
            URI uri = URI.create(url);
            phaseLatency = measureHttpPhases(resource, uri);
            String method = HttpAssertions.method(resource);
            String requestBody = resource.getRequestBody();
            HttpRequest.BodyPublisher publisher = requestBody == null || requestBody.isEmpty()
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(requestBody);
            Duration timeout = resource.getTimeoutSeconds() != null && resource.getTimeoutSeconds() > 0
                    ? Duration.ofSeconds(resource.getTimeoutSeconds())
                    : Duration.ofSeconds(15);
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(timeout)
                    .method(method, publisher);

            // Apply Basic Auth if a matching credential is configured for this URL
            Optional<ResourceTypeAuth> authOpt = authService.findMatchingAuth(url, "HTTP");
            authOpt.ifPresent(auth -> {
                String credentials = auth.getUsername() + ":" + auth.getPassword();
                String encoded = Base64.getEncoder().encodeToString(credentials.getBytes());
                requestBuilder.header("Authorization", "Basic " + encoded);
                log.debug("Applying Basic Auth '{}' to HTTP check for {}", auth.getName(), url);
            });
            // Configured headers win over stored auth (setHeader replaces).
            HttpAssertions.headers(resource.getRequestHeaders())
                    .forEach(header -> requestBuilder.setHeader(header[0], header[1]));

            HttpClient client = newClientBuilder(url, resource.isSkipTls())
                    .connectTimeout(resource.getTimeoutSeconds() != null && resource.getTimeoutSeconds() > 0
                            ? timeout : Duration.ofSeconds(10))
                    .followRedirects(resource.isFollowRedirects()
                            ? HttpClient.Redirect.NORMAL
                            : HttpClient.Redirect.NEVER)
                    .build();
            boolean readBody = HttpAssertions.hasKeyword(resource) && !"HEAD".equals(method);
            HttpResponse<?> response = readBody
                    ? client.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString())
                    : client.send(requestBuilder.build(), HttpResponse.BodyHandlers.discarding());
            int statusCode = response.statusCode();

            boolean statusOk = HttpAssertions.statusAccepted(resource.getExpectedStatusCodes(), statusCode);
            boolean keywordOk = !statusOk
                    || HttpAssertions.keywordSatisfied(resource, readBody ? (String) response.body() : null);
            String message = "HTTP " + statusCode;
            if (statusOk && !keywordOk) {
                message += " - " + HttpAssertions.keywordFailure(resource);
            }

            CheckResult result = CheckResult.builder()
                    .resource(resource)
                    .status(statusOk && keywordOk ? CheckStatus.AVAILABLE : CheckStatus.NOT_AVAILABLE)
                    .checkedAt(applicationTimeService.now())
                    .message(message)
                    .errorCode(statusOk && !keywordOk ? "KEYWORD_MISMATCH" : String.valueOf(statusCode))
                    .latencyMs(elapsedMillis(checkStartedNanos))
                    .dnsResolutionMs(phaseLatency.dnsResolutionMs())
                    .connectMs(phaseLatency.connectMs())
                    .tlsHandshakeMs(phaseLatency.tlsHandshakeMs())
                    .build();
            CheckResult saved = checkResultRepository.save(result);
            metricsService.recordCheckResult(saved);
            outageService.evaluate(resource);
            resourceStatusStreamService.publishResourceUpdate(resource);
            captureCertificate(resource, response);
            faviconService.refreshIfDue(resource, uriToFetch -> newClientBuilder(uriToFetch.toString(), resource.isSkipTls())
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build());
            return saved;
        } catch (Exception e) {
            String errorDetails = formatExceptionDetails(e, url);
            String errorCode = resolveConnectionErrorCode(e, url);
            log.warn("HTTP check failed for {}: {}", url, errorDetails, e);
            CheckResult result = CheckResult.builder()
                    .resource(resource)
                    .status(CheckFailureClassifier.resolveStatus(e))
                    .checkedAt(applicationTimeService.now())
                .message(errorDetails)
                    .errorCode(errorCode)
                    .latencyMs(elapsedMillis(checkStartedNanos))
                    .dnsResolutionMs(phaseLatency.dnsResolutionMs())
                    .connectMs(phaseLatency.connectMs())
                    .tlsHandshakeMs(phaseLatency.tlsHandshakeMs())
                    .build();
            CheckResult saved = checkResultRepository.save(result);
            metricsService.recordCheckResult(saved);
            outageService.evaluate(resource);
            resourceStatusStreamService.publishResourceUpdate(resource);
            inspectRejectedCertificate(resource, e, errorDetails);
            return saved;
        }
    }

    /** Stores the certificate of a completed request. Never affects the check result. */
    private void captureCertificate(MonitoredResource resource, HttpResponse<?> response) {
        try {
            if (!isHttps(resource.getTarget())) {
                certificateInspectionService.clear(resource);
                return;
            }
            recordCertificate(resource, response, resource.isSkipTls() ? null : Boolean.TRUE, null);
        } catch (Exception ex) {
            log.warn("Unable to store certificate details for {}: {}", resource.getTarget(), ex.getMessage());
        }
    }

    /**
     * After a failed TLS handshake, connects once more without verification to read the rejected
     * certificate. No credentials are sent, because the endpoint is untrusted.
     */
    private void inspectRejectedCertificate(MonitoredResource resource, Exception failure, String errorDetails) {
        if (!isHttps(resource.getTarget()) || !isHandshakeFailure(failure)) {
            return;
        }
        try (HttpClient client = createInspectionClient(resource.getTarget())) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(resource.getTarget()))
                    .timeout(Duration.ofSeconds(15))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            recordCertificate(resource, client.send(request, HttpResponse.BodyHandlers.discarding()),
                    Boolean.FALSE, errorDetails);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("Unable to inspect certificate of {}: {}", resource.getTarget(), ex.getMessage());
        }
    }

    private void recordCertificate(MonitoredResource resource, HttpResponse<?> response,
                                   Boolean verified, String verificationError) throws SSLPeerUnverifiedException {
        Optional<SSLSession> session = response.sslSession();
        if (session.isPresent() && session.get().getPeerCertificates()[0] instanceof X509Certificate leaf) {
            certificateInspectionService.record(resource, response.uri().getHost(), leaf, verified, verificationError);
        }
    }

    private static boolean isHttps(String target) {
        return target != null && target.regionMatches(true, 0, "https://", 0, 8);
    }

    private static boolean isHandshakeFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SSLHandshakeException) {
                return true;
            }
        }
        return false;
    }

    /** The next hop of a redirect response, or {@code null}. Like the JDK, never downgrades https to http. */
    private static URI redirectTarget(URI from, HttpResponse<?> response) {
        if (!REDIRECT_STATUS_CODES.contains(response.statusCode())) {
            return null;
        }
        return response.headers().firstValue("Location")
                .map(from::resolve)
                .filter(next -> "https".equalsIgnoreCase(next.getScheme())
                        || ("http".equalsIgnoreCase(next.getScheme()) && "http".equalsIgnoreCase(from.getScheme())))
                .orElse(null);
    }

    /** Client of a one-off check, which follows redirects itself. */
    HttpClient getHttpClient(String target, boolean skipTls) {
        return newClientBuilder(target, skipTls).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Client settings of a check: proxy, trusted certificates and skipTLS. */
    private HttpClient.Builder newClientBuilder(String target, boolean skipTls) {
        HttpClient.Builder builder = newClientBuilder(target);
        if (skipTls) {
            return disableTlsVerification(builder);
        }
        trustedCertificateService.applyTo(builder);
        return builder;
    }

    private HttpClient.Builder newClientBuilder(String target) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL);

        proxySettingsService.resolveHttpProxyForTarget(target).ifPresent(endpoint -> {
            builder.proxy(ProxySelector.of(InetSocketAddress.createUnresolved(endpoint.host(), endpoint.port())));
            if (endpoint.hasCredentials()) {
                builder.authenticator(new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(
                                endpoint.username(),
                                endpoint.password().toCharArray());
                    }
                });
            }
        });

        return builder;
    }

    /**
     * Client for reading certificates only. An {@link X509ExtendedTrustManager} is needed so that the
     * JDK does not add its own hostname check on top.
     */
    private HttpClient createInspectionClient(String target) throws GeneralSecurityException {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[]{new X509ExtendedTrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
            }

            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, new SecureRandom());
        return newClientBuilder(target).sslContext(sslContext).build();
    }

    private HttpClient.Builder disableTlsVerification(HttpClient.Builder builder) {
        try {
            TrustManager[] trustAllManagers = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAllManagers, new SecureRandom());

            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("");

            return builder
                    .sslContext(sslContext)
                    .sslParameters(sslParameters);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to initialize insecure HTTP client", ex);
        }
    }

    private Long elapsedMillis(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    private String formatInstantHttpErrorMessage(int statusCode, String body) {
        String normalizedBody = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        if (normalizedBody.isBlank()) {
            return "HTTP " + statusCode;
        }
        if (normalizedBody.length() > 500) {
            normalizedBody = normalizedBody.substring(0, 500) + "...";
        }
        return "HTTP " + statusCode + " - " + normalizedBody;
    }

    private String formatExceptionDetails(Throwable throwable, String targetUrl) {
        if (throwable == null) {
            return "Unknown error. " + describeTargetContext(targetUrl);
        }

        String message = throwable.getMessage();
        if (message != null && !message.isBlank()) {
            return throwable.getClass().getSimpleName() + ": " + message + ". " + describeTargetContext(targetUrl);
        }

        Throwable cause = throwable.getCause();
        if (cause != null) {
            String causeMessage = cause.getMessage();
            if (causeMessage != null && !causeMessage.isBlank()) {
                return throwable.getClass().getSimpleName() + " (caused by "
                        + cause.getClass().getSimpleName() + "): " + causeMessage + ". "
                        + describeTargetContext(targetUrl);
            }
            return throwable.getClass().getSimpleName() + " (caused by "
                    + cause.getClass().getSimpleName() + "). " + describeTargetContext(targetUrl);
        }

        if (throwable instanceof java.net.ConnectException) {
            return "ConnectException: connection failed (no detailed message from JVM). "
                    + describeTargetContext(targetUrl)
                    + ". Verify DNS/route, target reachability, and proxy endpoint/auth.";
        }

        return throwable.getClass().getSimpleName() + ". " + describeTargetContext(targetUrl);
    }

    private String describeTargetContext(String targetUrl) {
        String endpoint = targetUrl == null ? "" : targetUrl.trim();
        String hostPart = endpoint;

        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost();
            if (host != null && !host.isBlank()) {
                int port = uri.getPort() > 0 ? uri.getPort() : resolvePort(uri);
                hostPart = host + (port > 0 ? ":" + port : "");
            }
        } catch (Exception ignored) {
        }

        String route = proxySettingsService.resolveHttpProxyForTarget(endpoint)
                .map(proxy -> "proxy=" + proxy.host() + ":" + proxy.port())
                .orElse("proxy=direct");

        return "target=" + hostPart + ", " + route;
    }

    private String resolveConnectionErrorCode(Throwable throwable, String targetUrl) {
        Throwable root = rootCause(throwable);
        boolean viaProxy = proxySettingsService.resolveHttpProxyForTarget(targetUrl).isPresent();

        if (root instanceof URISyntaxException) {
            return "INVALID_URL";
        }
        if (root instanceof java.net.UnknownHostException) {
            return viaProxy ? "PROXY_DNS_ERROR" : "DNS_ERROR";
        }
        if (root instanceof HttpTimeoutException || root instanceof SocketTimeoutException) {
            return viaProxy ? "PROXY_TIMEOUT" : "TIMEOUT";
        }
        if (root instanceof ConnectException) {
            return viaProxy ? "PROXY_CONNECT_ERROR" : "CONNECT_ERROR";
        }
        if (root instanceof SSLHandshakeException) {
            return "TLS_HANDSHAKE_ERROR";
        }
        if (root instanceof SSLException) {
            return "TLS_ERROR";
        }
        return "CONNECTION_ERROR";
    }

    private Throwable rootCause(Throwable throwable) {
        Throwable current = throwable;
        while (current != null && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current == null ? throwable : current;
    }

    private LatencyMetrics measureHttpPhases(MonitoredResource resource, URI uri) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return new LatencyMetrics(null, null, null);
        }

        Long dnsResolutionMs = null;
        Long connectMs = null;
        Long tlsHandshakeMs = null;

        InetAddress[] addresses = null;
        long phaseStart = System.nanoTime();
        try {
            addresses = InetAddress.getAllByName(host);
            dnsResolutionMs = elapsedMillis(phaseStart);
        } catch (Exception ex) {
            log.debug("DNS phase timing unavailable for {}: {}", host, ex.getMessage());
        }

        int port = resolvePort(uri);
        if (addresses != null && addresses.length > 0 && port > 0) {
            try (Socket socket = new Socket()) {
                phaseStart = System.nanoTime();
                socket.connect(new InetSocketAddress(addresses[0], port), 5000);
                connectMs = elapsedMillis(phaseStart);

                if ("https".equalsIgnoreCase(uri.getScheme()) && !resource.isSkipTls()) {
                    phaseStart = System.nanoTime();
                    SSLSocketFactory sslFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                    try (SSLSocket sslSocket = (SSLSocket) sslFactory.createSocket(socket, host, port, true)) {
                        sslSocket.startHandshake();
                    }
                    tlsHandshakeMs = elapsedMillis(phaseStart);
                }
            } catch (IOException ex) {
                log.debug("Connection phase timing unavailable for {}:{}: {}", host, port, ex.getMessage());
            }
        }

        return new LatencyMetrics(dnsResolutionMs, connectMs, tlsHandshakeMs);
    }

    private int resolvePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        if ("https".equalsIgnoreCase(uri.getScheme())) {
            return 443;
        }
        if ("http".equalsIgnoreCase(uri.getScheme())) {
            return 80;
        }
        return -1;
    }

    private record LatencyMetrics(Long dnsResolutionMs, Long connectMs, Long tlsHandshakeMs) {
    }
}
