package dev.meteredbilling.tariffs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.meteredbilling.tariffs.TieredPricing.Tier;
import dev.meteredbilling.tariffs.TieredPricing.TierQuantity;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TieredPricingTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    /** First 100 kWh at 0.25, next 200 at 0.30, the rest at 0.40. */
    private static final TieredPricing THREE_TIERS = new TieredPricing(List.of(
            new Tier(d("100"), d("0.25")), new Tier(d("300"), d("0.30")), new Tier(null, d("0.40"))));

    @Test
    void validation() {
        assertThatThrownBy(() -> new TieredPricing(List.of())).hasMessageContaining("at least one tier");
        assertThatThrownBy(() -> new TieredPricing(List.of(new Tier(d("100"), d("0.25")))))
                .hasMessageContaining("unbounded");
        assertThatThrownBy(() -> new TieredPricing(List.of(new Tier(null, d("0.25")), new Tier(null, d("0.30")))))
                .hasMessageContaining("unbounded");
        assertThatThrownBy(() -> new TieredPricing(List.of(
                new Tier(d("100"), d("0.25")), new Tier(d("100"), d("0.30")), new Tier(null, d("0.4")))))
                .hasMessageContaining("strictly increase");
        assertThatThrownBy(() -> new Tier(null, d("-0.01"))).hasMessageContaining("negative");
        assertThatThrownBy(() -> new Tier(null, d("0.1234567"))).hasMessageContaining("more than 6 decimals");
    }

    @Test
    @DisplayName("a quantity inside the first block stays in it")
    void insideFirstTier() {
        assertThat(THREE_TIERS.allocate(d("80"), BigDecimal.ONE))
                .containsExactly(new TierQuantity(1, d("0"), d("100.000000"), d("80"), d("0.25")));
    }

    @Test
    @DisplayName("a quantity across blocks fills them in order")
    void acrossTiers() {
        List<TierQuantity> split = THREE_TIERS.allocate(d("450.5"), BigDecimal.ONE);

        assertThat(split).extracting(TierQuantity::quantity)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(d("100"), d("200"), d("150.5"));
    }

    @Test
    @DisplayName("exactly on a threshold fills the block and opens no other")
    void exactlyOnThreshold() {
        assertThat(THREE_TIERS.allocate(d("100"), BigDecimal.ONE)).hasSize(1);
        assertThat(THREE_TIERS.allocate(BigDecimal.ZERO, BigDecimal.ONE)).isEmpty();
    }

    @Test
    @DisplayName("half a period gets half of every block")
    void proRatedAllowance() {
        List<TierQuantity> split = THREE_TIERS.allocate(d("200"), d("0.5"));

        assertThat(split).extracting(TierQuantity::quantity)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(d("50"), d("100"), d("50"));
        assertThat(split.get(1).upTo()).isEqualByComparingTo("150");
    }
}
