package dev.meteredbilling.web;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class JsonConfiguration {

    /**
     * Every decimal (money, kWh, prices) is written as a JSON string: {@code "12.30"}, not
     * {@code 12.3}. A JSON number is a double in most clients, and a double cannot hold 0.1.
     * Requests accept either form; a string or a number is parsed straight into BigDecimal.
     */
    @Bean
    JsonMapperBuilderCustomizer decimalsAsStrings() {
        return builder -> builder.withConfigOverride(BigDecimal.class,
                override -> override.setFormat(JsonFormat.Value.forShape(JsonFormat.Shape.STRING)));
    }
}
