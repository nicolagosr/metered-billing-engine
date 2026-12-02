package dev.meteredbilling.tariffs;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Block pricing: the first {@code upToKwh} of a billing period at one price, the next block
 * at another, and so on. The last tier is unbounded ({@code upToKwh == null}).
 *
 * <p>Thresholds are cumulative and defined for a whole billing period. When a period is split
 * by a tariff change, each segment gets the thresholds scaled by its share of the period's
 * days ({@link #allocate(BigDecimal, BigDecimal)}), so the split neither grants nor removes
 * cheap allowance.
 */
public record TieredPricing(List<Tier> tiers) implements EnergyPricing {

    /** Scale of quantities (kWh), shared with the consumption module. */
    public static final int QUANTITY_SCALE = 6;

    public record Tier(BigDecimal upToKwh, BigDecimal unitPrice) {
        public Tier {
            Prices.requireUnitPrice(unitPrice, "tier unit price");
            if (upToKwh != null && upToKwh.signum() <= 0) {
                throw new IllegalArgumentException("tier upper bound must be positive");
            }
            if (upToKwh != null && upToKwh.stripTrailingZeros().scale() > QUANTITY_SCALE) {
                throw new IllegalArgumentException("tier upper bound has more than " + QUANTITY_SCALE + " decimals");
            }
        }
    }

    /** The share of one tier in a quantity: {@code quantity} kWh at {@code unitPrice}. */
    public record TierQuantity(int position, BigDecimal from, BigDecimal upTo, BigDecimal quantity, BigDecimal unitPrice) {
    }

    public TieredPricing {
        if (tiers == null || tiers.isEmpty()) {
            throw new IllegalArgumentException("tiered pricing needs at least one tier");
        }
        tiers = List.copyOf(tiers);
        BigDecimal previous = BigDecimal.ZERO;
        for (int i = 0; i < tiers.size(); i++) {
            Tier tier = tiers.get(i);
            boolean last = i == tiers.size() - 1;
            if (last != (tier.upToKwh() == null)) {
                throw new IllegalArgumentException("only the last tier is unbounded, and it must be");
            }
            if (!last) {
                if (tier.upToKwh().compareTo(previous) <= 0) {
                    throw new IllegalArgumentException("tier upper bounds must strictly increase");
                }
                previous = tier.upToKwh();
            }
        }
    }

    public static TieredPricing flat(BigDecimal unitPrice) {
        return new TieredPricing(List.of(new Tier(null, unitPrice)));
    }

    @Override
    public String model() {
        return "TIERED";
    }

    /**
     * Splits {@code quantity} over the tiers, with every threshold multiplied by
     * {@code allowanceFactor} (1 for a whole period). Scaled thresholds are rounded HALF_EVEN
     * to {@value #QUANTITY_SCALE} decimals; quantities are never rounded, so the tier
     * quantities always add up to {@code quantity} exactly. Tiers that receive nothing are
     * omitted.
     */
    public List<TierQuantity> allocate(BigDecimal quantity, BigDecimal allowanceFactor) {
        if (quantity.signum() < 0) {
            throw new IllegalArgumentException("quantity must not be negative");
        }
        if (allowanceFactor.signum() <= 0) {
            throw new IllegalArgumentException("allowance factor must be positive");
        }
        List<TierQuantity> result = new ArrayList<>();
        BigDecimal lower = BigDecimal.ZERO;
        BigDecimal remaining = quantity;
        for (int i = 0; i < tiers.size() && remaining.signum() > 0; i++) {
            Tier tier = tiers.get(i);
            BigDecimal upper = tier.upToKwh() == null ? null
                    : tier.upToKwh().multiply(allowanceFactor).setScale(QUANTITY_SCALE, RoundingMode.HALF_EVEN);
            BigDecimal take = upper == null ? remaining : remaining.min(upper.subtract(lower).max(BigDecimal.ZERO));
            if (take.signum() > 0) {
                result.add(new TierQuantity(i + 1, lower, upper, take, tier.unitPrice()));
                remaining = remaining.subtract(take);
            }
            if (upper != null) {
                lower = upper;
            }
        }
        return result;
    }
}
