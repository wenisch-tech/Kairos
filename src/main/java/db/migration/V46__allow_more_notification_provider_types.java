package db.migration;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Makes notification_provider.type accept newer provider types (SLACK, TEAMS, TELEGRAM, PAGERDUTY).
 * Older schemas carry a CHECK constraint (PostgreSQL) or ENUM column (H2) that only lists the
 * types known when the table was created. Same repair as V35 does for monitored_resource.
 */
public class V46__allow_more_notification_provider_types extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        if (!columnExists(context)) {
            return;
        }
        String product = context.getConnection().getMetaData().getDatabaseProductName().toLowerCase();
        try (Statement statement = context.getConnection().createStatement()) {
            if (product.contains("h2")) {
                statement.execute("ALTER TABLE notification_provider ALTER COLUMN type SET DATA TYPE VARCHAR(32)");
            } else if (product.contains("postgresql")) {
                statement.execute("""
                        DO $$
                        DECLARE c RECORD;
                        BEGIN
                            FOR c IN
                                SELECT con.conname AS name
                                FROM pg_constraint con
                                JOIN pg_class rel ON rel.oid = con.conrelid
                                WHERE rel.relname = 'notification_provider'
                                  AND con.contype = 'c'
                                  AND pg_get_constraintdef(con.oid) ILIKE '%type%'
                            LOOP
                                EXECUTE format('ALTER TABLE notification_provider DROP CONSTRAINT %I', c.name);
                            END LOOP;
                        END $$;
                        """);
            }
        }
    }

    /** The table is created by Hibernate on first start, so on a fresh database there is nothing to repair. */
    private boolean columnExists(Context context) throws Exception {
        DatabaseMetaData metaData = context.getConnection().getMetaData();
        for (String table : new String[] {"NOTIFICATION_PROVIDER", "notification_provider"}) {
            for (String column : new String[] {"TYPE", "type"}) {
                try (ResultSet resultSet = metaData.getColumns(null, null, table, column)) {
                    if (resultSet.next()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
