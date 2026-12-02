package dev.meteredbilling.tariffs;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * How a tariff version prices energy. A version uses exactly one model; a flat price is a
 * {@link TieredPricing} with a single unbounded tier.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "model")
@JsonSubTypes({
        @JsonSubTypes.Type(value = TieredPricing.class, name = "TIERED"),
        @JsonSubTypes.Type(value = TimeOfUsePricing.class, name = "TIME_OF_USE")
})
public sealed interface EnergyPricing permits TieredPricing, TimeOfUsePricing {

    String model();
}
