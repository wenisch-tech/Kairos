package tech.wenisch.kairos.config;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Replicas of a Deployment start at the same time and migrate the same empty PostgreSQL database. */
class FlywayConcurrentStartupTest {

    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void start() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is required for this test");
        postgres = new PostgreSQLContainer("postgres:17-alpine");
        postgres.start();
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @RepeatedTest(30)
    void replicasMigratingAnEmptyDatabaseAtTheSameTimeBothSucceed(RepetitionInfo repetition) throws Exception {
        String database = "startup" + repetition.getCurrentRepetition();
        try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/" + database);

        CyclicBarrier together = new CyclicBarrier(2);
        // The race window is narrow, so the second replica trails by a different amount in every repetition.
        long lagMillis = (repetition.getCurrentRepetition() - 1) * 5L;
        CompletableFuture<Void> replicaA = CompletableFuture.runAsync(() -> migrate(url, together, 0));
        CompletableFuture<Void> replicaB = CompletableFuture.runAsync(() -> migrate(url, together, lagMillis));

        assertThatCode(() -> CompletableFuture.allOf(replicaA, replicaB).get()).doesNotThrowAnyException();
    }

    /** Migrates the way the application does: same Java migrations, strategy and Flyway settings. */
    private static void migrate(String url, CyclicBarrier together, long lagMillis) {
        FlywayMigrationConfig config = new FlywayMigrationConfig();
        FluentConfiguration configuration = Flyway.configure()
                .dataSource(url, postgres.getUsername(), postgres.getPassword())
                .baselineOnMigrate(true)
                .baselineVersion("0");
        config.kairosFlywayJavaMigrations().customize(configuration);
        Flyway flyway = configuration.load();
        try {
            together.await();
            Thread.sleep(lagMillis);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        config.kairosFlywayRepairThenMigrate().migrate(flyway);
    }
}
