package ch.jinyanshao.reconciler.adapter.in.web;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI swissPaymentReconcilerOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Swiss Payment Reconciler API")
                        .version("1.0.0")
                        .description("""
                                Swiss QR-Bill issuance, ISO 20022 (camt.054.001.08 / camt.053.001.08)
                                receivables reconciliation, and append-only Swiss KMU double-entry ledger API.
                                """)
                        .license(new License().name("MIT").url("https://opensource.org/licenses/MIT")));
    }
}
