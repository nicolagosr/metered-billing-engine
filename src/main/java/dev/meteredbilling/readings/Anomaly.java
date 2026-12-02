package dev.meteredbilling.readings;

/**
 * Why a reading was kept out of the register series. Classification compares the reading
 * with its neighbours among the valid readings at the moment it arrives, and is never
 * revised afterwards: see ADR 002.
 */
public enum Anomaly {
    /** Lower than the valid reading just before it: a register reset, a swap, or a bad read. */
    BELOW_PREVIOUS,
    /** Higher than the valid reading just after it (it arrived late, out of order). */
    ABOVE_NEXT,
    /** Another valid reading already exists at the same instant. */
    DUPLICATE_TIMESTAMP
}
