package dev.meteredbilling.web;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI document at {@code /v3/api-docs}, Swagger UI at {@code /swagger-ui.html}. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    @Bean
    OpenAPI meteredBillingOpenApi() {
        return new OpenAPI().info(new Info()
                .title("metered-billing-engine")
                .version("v1")
                .description("Usage-based billing for metered utilities. Decimals are JSON strings; "
                        + "errors are RFC 9457 problem details with a stable `code` on 409.")
                .license(new License().name("MIT").url("https://opensource.org/license/mit")));
    }
}
