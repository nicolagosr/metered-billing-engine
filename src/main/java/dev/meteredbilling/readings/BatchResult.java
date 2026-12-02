package dev.meteredbilling.readings;

import java.util.List;

/** Per-item outcomes, in the order of the request. */
public record BatchResult(int created, int replayed, int rejected, List<Item> results) {

    public enum Outcome { CREATED, REPLAYED, REJECTED }

    /** {@code reading} for CREATED and REPLAYED; {@code code} and {@code detail} for REJECTED. */
    public record Item(int index, Outcome outcome, MeterReading reading, String code, String detail) {
    }

    static BatchResult of(List<Item> items) {
        int created = 0;
        int replayed = 0;
        int rejected = 0;
        for (Item item : items) {
            switch (item.outcome()) {
                case CREATED -> created++;
                case REPLAYED -> replayed++;
                case REJECTED -> rejected++;
            }
        }
        return new BatchResult(created, replayed, rejected, items);
    }
}
