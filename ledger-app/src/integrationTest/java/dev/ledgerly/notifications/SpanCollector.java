package dev.ledgerly.notifications;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Collects the spans the application would export, so a test can look at them. */
@TestConfiguration(proxyBeanMethods = false)
class SpanCollector {

    @Bean
    InMemorySpanExporter inMemorySpanExporter() {
        return InMemorySpanExporter.create();
    }
}
