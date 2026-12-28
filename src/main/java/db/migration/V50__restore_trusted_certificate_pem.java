package db.migration;

import java.sql.ResultSet;
import java.sql.Statement;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Repairs trusted certificates stored on PostgreSQL while the entity was mapped as a large object: the TEXT
 * column then holds the object's id instead of the PEM. The PEM is copied back into the column and the large
 * object removed. Rows whose object no longer exists (for example after vacuumlo) cannot be read and are
 * deleted, so that the certificate can be uploaded again.
 */
public class V50__restore_trusted_certificate_pem extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        String product = context.getConnection().getMetaData().getDatabaseProductName().toLowerCase();
        if (!product.contains("postgresql")) {
            return;
        }
        try (Statement statement = context.getConnection().createStatement()) {
            try (ResultSet table = statement.executeQuery("SELECT to_regclass('trusted_certificate') IS NOT NULL")) {
                table.next();
                if (!table.getBoolean(1)) {
                    return;
                }
            }
            statement.execute("""
                    DO $$
                    DECLARE r RECORD;
                    BEGIN
                        FOR r IN SELECT id, name, pem FROM trusted_certificate WHERE pem ~ '^[0-9]+$'
                        LOOP
                            IF EXISTS (SELECT 1 FROM pg_largeobject_metadata WHERE oid = r.pem::oid) THEN
                                UPDATE trusted_certificate SET pem = convert_from(lo_get(r.pem::oid), 'UTF8') WHERE id = r.id;
                                PERFORM lo_unlink(r.pem::oid);
                            ELSE
                                RAISE WARNING 'Removing unreadable trusted certificate "%": upload it again', r.name;
                                DELETE FROM trusted_certificate WHERE id = r.id;
                            END IF;
                        END LOOP;
                    END $$;
                    """);
        }
    }
}
