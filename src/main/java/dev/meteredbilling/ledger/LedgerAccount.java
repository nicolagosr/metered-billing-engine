package dev.meteredbilling.ledger;

/**
 * The chart of accounts. Each journal entry is also tagged with the customer account it
 * concerns, so these act as per-customer sub-ledgers.
 */
public enum LedgerAccount {
    /** Asset, debit-normal: what customers owe. */
    ACCOUNTS_RECEIVABLE,
    /** Income, credit-normal: what has been billed. */
    REVENUE,
    /** Asset, debit-normal: what has been received. */
    CASH
}
