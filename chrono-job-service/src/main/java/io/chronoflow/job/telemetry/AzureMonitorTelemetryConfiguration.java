package io.chronoflow.job.telemetry;

import com.azure.monitor.opentelemetry.autoconfigure.AzureMonitorAutoConfigure;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdkBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

/**
 * Wires Azure Monitor OpenTelemetry Distro for the {@code azure} profile only.
 * Connection string comes from Key Vault ({@code applicationinsights-connection-string})
 * mapped to {@code applicationinsights.connection.string} — never hardcoded.
 * Default/local profile keeps Micrometer → OTLP → Compose collector/Jaeger unchanged.
 * Inactive under the {@code test} profile so integration tests can boot azure datasource
 * wiring without a live Application Insights endpoint.
 */
@Configuration
@Profile("azure & !test")
public class AzureMonitorTelemetryConfiguration {

    public static final String TRACER_NAME = "io.chronoflow.job";

    @Bean(destroyMethod = "close")
    @Primary
    OpenTelemetrySdk azureMonitorOpenTelemetrySdk(
            @Value("${applicationinsights.connection.string}") String connectionString
    ) {
        if (connectionString == null || connectionString.isBlank()) {
            throw new IllegalStateException(
                    "applicationinsights.connection.string is required under the azure profile. "
                            + "Store it in Key Vault as secret 'applicationinsights-connection-string'."
            );
        }
        AutoConfiguredOpenTelemetrySdkBuilder sdkBuilder = AutoConfiguredOpenTelemetrySdk.builder();
        AzureMonitorAutoConfigure.customize(sdkBuilder, connectionString.trim());
        return sdkBuilder.build().getOpenTelemetrySdk();
    }

    @Bean
    @Primary
    OpenTelemetry openTelemetry(OpenTelemetrySdk azureMonitorOpenTelemetrySdk) {
        return azureMonitorOpenTelemetrySdk;
    }

    @Bean
    Tracer chronoflowTracer(OpenTelemetry openTelemetry) {
        return openTelemetry.getTracer(TRACER_NAME);
    }
}
