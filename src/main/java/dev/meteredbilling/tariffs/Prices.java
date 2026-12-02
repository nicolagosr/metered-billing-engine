package dev.meteredbilling.tariffs;

import java.math.BigDecimal;

/** Validation shared by every price and threshold in a tariff. */
final class Prices {

    /** Unit prices carry up to six decimals (0.312345 EUR/kWh); the database enforces the same. */
    static final int MAX_PRICE_SCALE = 6;

    private Prices() {
    }

    static BigDecimal requireUnitPrice(BigDecimal price, String what) {
        if (price == null) {
            throw new IllegalArgumentException(what + " is required");
        }
        if (price.signum() < 0) {
            throw new IllegalArgumentException(what + " must not be negative");
        }
        if (price.stripTrailingZeros().scale() > MAX_PRICE_SCALE) {
            throw new IllegalArgumentException(what + " has more than " + MAX_PRICE_SCALE + " decimals: " + price);
        }
        return price;
    }
}
