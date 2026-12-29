package tech.wenisch.kairos.config;

import db.migration.V10__convert_jpa_jdbc_not_available_to_unknown;
import db.migration.V15__deduplicate_docker_resources_by_target;
import db.migration.V16__resource_multi_group;
import db.migration.V17__add_custom_header_settings;
import db.migration.V18__add_outage_retention_config;
import db.migration.V19__add_resource_discovery_tables;
import db.migration.V20__add_instant_check_settings;
import db.migration.V21__add_openshift_route_discovery_config;
import db.migration.V22__increase_discovery_service_auth_password_size;
import db.migration.V23__add_dashboard_auto_group_threshold;
import db.migration.V24__adjust_dashboard_auto_group_threshold_default_to_10;
import db.migration.V28__add_proxy_settings;
import db.migration.V29__add_only_tagged_resources_to_discovery;
import db.migration.V2__expand_resource_type_for_dockerrepository;
import db.migration.V30__add_application_time_zone_setting;
import db.migration.V31__add_availability_percentage_decimal_places_setting;
import db.migration.V32__repair_availability_percentage_decimal_places_setting;
import db.migration.V44__allow_ping_dns_heartbeat_resource_types;
import db.migration.V46__allow_more_notification_provider_types;
import db.migration.V50__restore_trusted_certificate_pem;
import db.migration.V4__backfill_outages_from_history;
import db.migration.V6__add_check_history_retention_config;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.flywaydb.core.api.FlywayException;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class FlywayMigrationConfig {

    // PostgreSQL advisory lock key ("Kairos" in ASCII). It only has to differ from the keys Flyway uses itself.
    private static final long STARTUP_MIGRATION_LOCK = 0x4B6169726F73L;

    @Bean
    FlywayConfigurationCustomizer kairosFlywayJavaMigrations() {
        return configuration -> configuration.javaMigrations(
                new V2__expand_resource_type_for_dockerrepository(),
                new V4__backfill_outages_from_history(),
                new V6__add_check_history_retention_config(),
                new V10__convert_jpa_jdbc_not_available_to_unknown(),
                new V15__deduplicate_docker_resources_by_target(),
                new V16__resource_multi_group(),
                new V17__add_custom_header_settings(),
                new V18__add_outage_retention_config(),
                new V19__add_resource_discovery_tables(),
                new V20__add_instant_check_settings(),
                new V21__add_openshift_route_discovery_config(),
                new V22__increase_discovery_service_auth_password_size(),
                new V23__add_dashboard_auto_group_threshold(),
                new V24__adjust_dashboard_auto_group_threshold_default_to_10(),
                new V28__add_proxy_settings(),
                new V29__add_only_tagged_resources_to_discovery(),
                new V30__add_application_time_zone_setting(),
                new V31__add_availability_percentage_decimal_places_setting(),
                new V32__repair_availability_percentage_decimal_places_setting(),
                new V44__allow_ping_dns_heartbeat_resource_types(),
                new V46__allow_more_notification_provider_types(),
                new V50__restore_trusted_certificate_pem()
        );
    }

    // V37 was edited (CLOB -> TEXT) after release; repair realigns the checksum on databases that already applied it.
    @Bean
    FlywayMigrationStrategy kairosFlywayRepairThenMigrate() {
        return flyway -> oneReplicaAtATime(flyway.getConfiguration().getDataSource(), () -> {
            flyway.repair();
            flyway.migrate();
        });
    }

    // Flyway's own locking does not cover the check-then-baseline step, so replicas that start together on an
    // empty PostgreSQL database could fail with "schema history table already exists, and is empty".
    private static void oneReplicaAtATime(DataSource dataSource, Runnable migration) {
        try (Connection connection = dataSource.getConnection()) {
            if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                migration.run();
                return;
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT pg_advisory_lock(" + STARTUP_MIGRATION_LOCK + ")");
                try {
                    migration.run();
                } finally {
                    // The connection goes back to the pool, so closing it would not release the lock.
                    statement.execute("SELECT pg_advisory_unlock(" + STARTUP_MIGRATION_LOCK + ")");
                }
            }
        } catch (SQLException e) {
            throw new FlywayException("Could not lock the database for the startup migration", e);
        }
    }
}
