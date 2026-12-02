package tech.wenisch.kairos.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.wenisch.kairos.entity.TrustedCertificate;
import tech.wenisch.kairos.repository.TrustedCertificateRepository;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TrustedCertificateServiceTest {

    private final List<TrustedCertificate> store = new ArrayList<>();
    private TrustedCertificateService service;
    private String pem;

    @BeforeEach
    void setUp() throws Exception {
        TrustedCertificateRepository repo = mock(TrustedCertificateRepository.class);
        when(repo.save(any(TrustedCertificate.class))).thenAnswer(inv -> {
            TrustedCertificate c = inv.getArgument(0);
            store.add(c);
            return c;
        });
        when(repo.findAll()).thenAnswer(inv -> new ArrayList<>(store));
        when(repo.existsByFingerprintSha256(anyString()))
                .thenAnswer(inv -> store.stream().anyMatch(c -> c.getFingerprintSha256().equals(inv.getArgument(0))));
        service = new TrustedCertificateService(repo);
        pem = generateSelfSignedPem();
    }

    @Test
    void addsCertificateAndBuildsSslContext() {
        assertThat(service.getSslContext()).isNull();
        assertThat(service.add("My CA", pem.getBytes(StandardCharsets.UTF_8))).isEqualTo(1);
        assertThat(store).hasSize(1);
        assertThat(store.get(0).getName()).isEqualTo("My CA");
        assertThat(service.getSslContext()).isNotNull();
    }

    @Test
    void skipsDuplicates() {
        service.add("a", pem.getBytes(StandardCharsets.UTF_8));
        assertThat(service.add("a", pem.getBytes(StandardCharsets.UTF_8))).isZero();
    }

    @Test
    void rejectsGarbage() {
        assertThatThrownBy(() -> service.add("x", "not a cert".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.add("x", new byte[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String generateSelfSignedPem() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("kairos-cert");
        java.nio.file.Path ks = dir.resolve("ks.p12");
        String keytool = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=Test CA",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", "changeit",
                "-ext", "bc:c");
        return run(keytool, "-exportcert", "-rfc", "-alias", "t", "-keystore", ks.toString(), "-storepass", "changeit");
    }

    private static String run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            in.transferTo(out);
        }
        p.waitFor(30, TimeUnit.SECONDS);
        return out.toString(StandardCharsets.UTF_8);
    }
}
