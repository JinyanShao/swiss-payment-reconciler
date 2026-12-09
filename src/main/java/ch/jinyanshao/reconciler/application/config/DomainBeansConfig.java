package ch.jinyanshao.reconciler.application.config;

import ch.jinyanshao.reconciler.domain.service.InvoiceMatchingAdvisor;
import ch.jinyanshao.reconciler.domain.service.ReconciliationEngine;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DomainBeansConfig {

    @Bean
    ReconciliationEngine reconciliationEngine() {
        return new ReconciliationEngine();
    }

    @Bean
    InvoiceMatchingAdvisor invoiceMatchingAdvisor() {
        return new InvoiceMatchingAdvisor();
    }

    @Bean
    Clock systemClock() {
        return Clock.systemUTC();
    }
}
