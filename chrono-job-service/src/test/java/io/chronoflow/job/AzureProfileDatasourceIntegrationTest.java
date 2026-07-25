package io.chronoflow.job;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Boots the {@code azure} profile against Testcontainers Postgres (stand-in for
 * Azure Database for PostgreSQL Flexible Server). Covers Stage 1 azure datasource /
 * Flyway wiring that {@link TenantControllerIntegrationTest} does not exercise
 * (that class uses the default/local profile).
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        classes = {
                ChronoJobServiceApplication.class,
                AzureProfileDatasourceIntegrationTest.NoOpAzureTelemetryTestConfig.class
        }
)
@ActiveProfiles({"azure", "test"})
class AzureProfileDatasourceIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("chronoflow")
            .withUsername("chronoadmin")
            .withPassword("chrono-azure-it");

    @DynamicPropertySource
    static void registerAzureFlexibleServerProps(DynamicPropertyRegistry registry) {
        // Same env-style knobs as App Service / AZURE_SETUP.md (Flexible Server stand-in).
        registry.add("AZURE_POSTGRES_HOST", postgres::getHost);
        registry.add("AZURE_POSTGRES_PORT", () -> String.valueOf(postgres.getFirstMappedPort()));
        registry.add("AZURE_POSTGRES_DATABASE", postgres::getDatabaseName);
        registry.add("AZURE_POSTGRES_USERNAME", postgres::getUsername);
        registry.add("AZURE_POSTGRES_PASSWORD", postgres::getPassword);

        // application-azure.yml appends sslmode=require (correct for Azure); local TC has no TLS.
        registry.add("spring.datasource.url", () -> {
            String jdbc = postgres.getJdbcUrl();
            return jdbc + (jdbc.contains("?") ? "&" : "?") + "sslmode=disable";
        });
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        // Do not call a real vault during IT; endpoint still resolves the azure YAML placeholder.
        registry.add("AZURE_KEYVAULT_ENDPOINT", () -> "https://example.vault.azure.net/");
        registry.add("spring.cloud.azure.keyvault.secret.property-source-enabled", () -> "false");

        // Empty broker is fine for context load; producer is unused in this test.
        registry.add("AZURE_KAFKA_BOOTSTRAP_SERVERS", () -> "");
    }

    /**
     * Supplies a no-op Tracer under {@code azure}+{@code test} (production Azure Monitor
     * config is {@code azure & !test}).
     */
    @TestConfiguration
    static class NoOpAzureTelemetryTestConfig {

        @Bean(destroyMethod = "close")
        @Primary
        OpenTelemetrySdk azureMonitorOpenTelemetrySdk() {
            return OpenTelemetrySdk.builder().build();
        }

        @Bean
        @Primary
        OpenTelemetry openTelemetry(OpenTelemetrySdk azureMonitorOpenTelemetrySdk) {
            return azureMonitorOpenTelemetrySdk;
        }

        @Bean
        @Primary
        Tracer chronoflowTracer(OpenTelemetry openTelemetry) {
            return openTelemetry.getTracer("io.chronoflow.job");
        }
    }

    @MockBean
    @SuppressWarnings("rawtypes")
    private KafkaTemplate kafkaTemplate;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private Environment environment;

    @Autowired
    private DataSource dataSource;

    @Test
    void azureProfile_bootsAgainstPostgres_withFlywaySchema() {
        assertThat(environment.getActiveProfiles()).contains("azure");
        assertThat(applicationContext.getBeanNamesForType(RedisConnectionFactory.class)).isEmpty();

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        Integer flywayVersionCount = jdbc.queryForObject(
                """
                        SELECT COUNT(*) FROM flyway_schema_history_job
                        WHERE version = '1' AND success = true
                        """,
                Integer.class
        );
        assertThat(flywayVersionCount).isEqualTo(1);

        Integer tenantTableExists = jdbc.queryForObject(
                """
                        SELECT COUNT(*) FROM information_schema.tables
                        WHERE table_schema = 'public' AND table_name = 'tenant'
                        """,
                Integer.class
        );
        assertThat(tenantTableExists).isEqualTo(1);

        // Username came through the azure Flexible Server-style credentials (not local defaults).
        assertThat(environment.getProperty("AZURE_POSTGRES_USERNAME")).isEqualTo("chronoadmin");
        assertThat(environment.getProperty("spring.datasource.username")).isEqualTo("chronoadmin");
    }
}
