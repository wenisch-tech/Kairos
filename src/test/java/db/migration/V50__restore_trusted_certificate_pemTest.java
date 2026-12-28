package db.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

class V50__restore_trusted_certificate_pemTest {

    @Test
    void restoresPemFromLargeObjectsAndRemovesRowsThatCannotBeRead() throws Exception {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is required");
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE trusted_certificate (id INT, name TEXT, pem TEXT NOT NULL)");
                statement.execute("INSERT INTO trusted_certificate VALUES "
                        + "(1, 'large object', lo_from_bytea(0, convert_to('PEM-ONE', 'UTF8'))::text), "
                        + "(2, 'lost object', '999999'), "
                        + "(3, 'already fine', 'PEM-THREE')");
                Context context = mock(Context.class);
                when(context.getConnection()).thenReturn(connection);

                new V50__restore_trusted_certificate_pem().migrate(context);

                Map<Integer, String> rows = new LinkedHashMap<>();
                try (ResultSet result = statement.executeQuery("SELECT id, pem FROM trusted_certificate ORDER BY id")) {
                    while (result.next()) {
                        rows.put(result.getInt(1), result.getString(2));
                    }
                }
                assertThat(rows).containsExactly(Map.entry(1, "PEM-ONE"), Map.entry(3, "PEM-THREE"));
                try (ResultSet result = statement.executeQuery("SELECT count(*) FROM pg_largeobject_metadata")) {
                    result.next();
                    assertThat(result.getInt(1)).isZero();
                }
            }
        }
    }
}
