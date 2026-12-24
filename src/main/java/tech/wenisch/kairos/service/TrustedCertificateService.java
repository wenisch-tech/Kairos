package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.TrustedCertificate;
import tech.wenisch.kairos.repository.TrustedCertificateRepository;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Manages admin-supplied trusted CA certificates and builds an {@link SSLContext} that trusts the
 * JDK default CAs plus those certificates.
 */
@Service
@RequiredArgsConstructor
public class TrustedCertificateService {

    static final int MAX_CERTIFICATES_PER_UPLOAD = 50;

    private final TrustedCertificateRepository repository;

    private volatile SSLContext cachedContext;
    private volatile boolean cacheValid;
    private volatile long builtAtNanos;

    /**
     * Certificates may be changed on another replica, which cannot reach this cache. Rebuilding every so often
     * (one query and one key store) keeps all replicas within this delay of the stored certificates.
     */
    private static final long MAX_CACHE_AGE_NANOS = TimeUnit.SECONDS.toNanos(30);

    public List<TrustedCertificate> list() {
        return repository.findAllByOrderByNameAsc();
    }

    /**
     * Parses PEM or DER encoded certificate data (bundles allowed) and stores each new certificate.
     *
     * @return the number of certificates added (duplicates are skipped)
     */
    public synchronized int add(String name, byte[] data) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("No certificate data provided.");
        }
        Collection<? extends java.security.cert.Certificate> parsed;
        try {
            parsed = CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(data));
        } catch (CertificateException ex) {
            throw new IllegalArgumentException("Could not parse certificate: " + ex.getMessage(), ex);
        }
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException("No X.509 certificate found in the provided data.");
        }
        if (parsed.size() > MAX_CERTIFICATES_PER_UPLOAD) {
            throw new IllegalArgumentException("Too many certificates in one upload (max " + MAX_CERTIFICATES_PER_UPLOAD + ").");
        }
        int added = 0;
        for (java.security.cert.Certificate c : parsed) {
            if (!(c instanceof X509Certificate cert)) {
                continue;
            }
            String fingerprint = fingerprint(cert);
            if (repository.existsByFingerprintSha256(fingerprint)) {
                continue;
            }
            String subject = cert.getSubjectX500Principal().getName();
            String label = (name == null || name.isBlank()) ? subject : name.trim();
            if (label.length() > 255) {
                label = label.substring(0, 255);
            }
            repository.save(TrustedCertificate.builder()
                    .name(label)
                    .subject(truncate(subject))
                    .issuer(truncate(cert.getIssuerX500Principal().getName()))
                    .fingerprintSha256(fingerprint)
                    .notBefore(toLocal(cert.getNotBefore()))
                    .notAfter(toLocal(cert.getNotAfter()))
                    .pem(toPem(cert))
                    .createdAt(LocalDateTime.now())
                    .build());
            added++;
        }
        invalidate();
        return added;
    }

    public synchronized void delete(Long id) {
        repository.deleteById(id);
        invalidate();
    }

    /** Applies the custom trust to the builder when custom certificates exist; otherwise leaves defaults. */
    public void applyTo(HttpClient.Builder builder) {
        SSLContext context = getSslContext();
        if (context != null) {
            builder.sslContext(context);
        }
    }

    /** @return an SSLContext trusting default CAs plus custom certs, or {@code null} if none are configured. */
    public SSLContext getSslContext() {
        if (isStale()) {
            synchronized (this) {
                if (isStale()) {
                    cachedContext = build();
                    builtAtNanos = System.nanoTime();
                    cacheValid = true;
                }
            }
        }
        return cachedContext;
    }


    private boolean isStale() {
        return !cacheValid || System.nanoTime() - builtAtNanos > MAX_CACHE_AGE_NANOS;
    }

    private void invalidate() {
        cacheValid = false;
        cachedContext = null;
    }

    private SSLContext build() {
        List<TrustedCertificate> stored = repository.findAll();
        if (stored.isEmpty()) {
            return null;
        }
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            KeyStore custom = KeyStore.getInstance(KeyStore.getDefaultType());
            custom.load(null, null);
            int i = 0;
            for (TrustedCertificate tc : stored) {
                try {
                    X509Certificate cert = (X509Certificate) factory.generateCertificate(
                            new ByteArrayInputStream(tc.getPem().getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
                    custom.setCertificateEntry("custom-" + i++, cert);
                } catch (CertificateException ignored) {
                    // skip unreadable entries rather than breaking all outbound TLS
                }
            }
            X509TrustManager defaults = trustManager(null);
            X509TrustManager extra = trustManager(custom);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new CompositeTrustManager(defaults, extra)}, new SecureRandom());
            return context;
        } catch (GeneralSecurityException | java.io.IOException ex) {
            throw new IllegalStateException("Failed to build SSL context with custom certificates", ex);
        }
    }

    private static X509TrustManager trustManager(KeyStore keyStore) throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keyStore);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager x) {
                return x;
            }
        }
        throw new GeneralSecurityException("No X509TrustManager available");
    }

    static String fingerprint(X509Certificate cert) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            return HexFormat.ofDelimiter(":").withUpperCase().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String toPem(X509Certificate cert) {
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(cert.getEncoded());
            return "-----BEGIN CERTIFICATE-----\n" + body + "\n-----END CERTIFICATE-----\n";
        } catch (CertificateException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static LocalDateTime toLocal(java.util.Date date) {
        return LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
    }

    private static String truncate(String value) {
        return value != null && value.length() > 1000 ? value.substring(0, 1000) : value;
    }

    /** Accepts a chain if either the JDK default trust or the custom trust accepts it. */
    private static final class CompositeTrustManager implements X509TrustManager {
        private final X509TrustManager defaults;
        private final X509TrustManager custom;

        CompositeTrustManager(X509TrustManager defaults, X509TrustManager custom) {
            this.defaults = defaults;
            this.custom = custom;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                defaults.checkClientTrusted(chain, authType);
            } catch (CertificateException ex) {
                custom.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                defaults.checkServerTrusted(chain, authType);
            } catch (CertificateException ex) {
                custom.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> all = new ArrayList<>(List.of(defaults.getAcceptedIssuers()));
            all.addAll(List.of(custom.getAcceptedIssuers()));
            return all.toArray(new X509Certificate[0]);
        }
    }
}
