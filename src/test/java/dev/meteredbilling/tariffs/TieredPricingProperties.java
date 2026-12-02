package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.tariffs.TieredPricing.Tier;
import dev.meteredbilling.tariffs.TieredPricing.TierQuantity;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

class TieredPricingProperties {

    @Provide
    Arbitrary<TieredPricing> pricings() {
        return Arbitraries.integers().between(1, 5000).set().ofMinSize(0).ofMaxSize(4).map(bounds -> {
            List<Tier> tiers = new ArrayList<>();
            for (int bound : new TreeSet<>(bounds)) {
                tiers.add(new Tier(BigDecimal.valueOf(bound), new BigDecimal("0.25")));
            }
            tiers.add(new Tier(null, new BigDecimal("0.40")));
            return new TieredPricing(tiers);
        });
    }

    @Provide
    Arbitrary<BigDecimal> quantities() {
        return Arbitraries.bigDecimals().between(BigDecimal.ZERO, new BigDecimal("20000")).ofScale(6);
    }

    @Provide
    Arbitrary<BigDecimal> factors() {
        return Arbitraries.integers().between(1, 31).map(days -> BigDecimal.valueOf(days)
                .divide(BigDecimal.valueOf(31), 12, java.math.RoundingMode.HALF_EVEN));
    }

    @Property
    void tierQuantitiesAddUpToTheQuantityExactly(
            @ForAll("pricings") TieredPricing pricing, @ForAll("quantities") BigDecimal quantity,
            @ForAll("factors") BigDecimal factor) {
        List<TierQuantity> split = pricing.allocate(quantity, factor);

        BigDecimal sum = split.stream().map(TierQuantity::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(sum).isEqualByComparingTo(quantity);
    }

    @Property
    void blocksFillInOrderAndNeverExceedTheirWidth(
            @ForAll("pricings") TieredPricing pricing, @ForAll("quantities") BigDecimal quantity,
            @ForAll("factors") BigDecimal factor) {
        List<TierQuantity> split = pricing.allocate(quantity, factor);

        for (int i = 0; i < split.size(); i++) {
            TierQuantity tier = split.get(i);
            assertThat(tier.quantity().signum()).isPositive();
            if (tier.upTo() != null) {
                BigDecimal width = tier.upTo().subtract(tier.from());
                assertThat(tier.quantity()).isLessThanOrEqualTo(width);
                if (i < split.size() - 1) {
                    assertThat(tier.quantity()).as("a block before the last used one is full").isEqualByComparingTo(width);
                }
            }
        }
    }
}
