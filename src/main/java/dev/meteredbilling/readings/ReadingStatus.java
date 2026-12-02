package dev.meteredbilling.readings;

public enum ReadingStatus {
    /** Part of the meter's register series; used for consumption. */
    VALID,
    /** Stored as evidence, flagged with an {@link Anomaly}, excluded from consumption. */
    ANOMALOUS
}
