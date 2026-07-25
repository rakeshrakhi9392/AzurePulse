package io.chronoflow.job.telemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides a Tracer for domain spans under the default/local profile
 * (Micrometer OTel bridge + OTLP). The azure profile supplies its own Tracer bean.
 */
@Configuration
public class ChronoflowTracingConfiguration {

    @Bean
    @ConditionalOnMissingBean(Tracer.class)
    Tracer chronoflowTracer(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        OpenTelemetry openTelemetry = openTelemetryProvider.getIfAvailable(OpenTelemetry::noop);
        return openTelemetry.getTracer(AzureMonitorTelemetryConfiguration.TRACER_NAME);
    }
}
