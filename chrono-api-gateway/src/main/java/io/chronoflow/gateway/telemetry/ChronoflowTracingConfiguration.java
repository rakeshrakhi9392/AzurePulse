package io.chronoflow.gateway.telemetry;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChronoflowTracingConfiguration {

    public static final String TRACER_NAME = "io.chronoflow.gateway";

    @Bean
    Tracer chronoflowTracer(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        OpenTelemetry openTelemetry = openTelemetryProvider.getIfAvailable(OpenTelemetry::noop);
        return openTelemetry.getTracer(TRACER_NAME);
    }
}
