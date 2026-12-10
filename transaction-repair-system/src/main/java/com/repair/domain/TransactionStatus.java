package com.repair.domain;

/**
 * Lifecycle of a transaction.
 * <pre>
 * RECEIVED -> PROCESSING -> SENT
 *                  |   ^
 *                  v   |  (auto-retry or manual release)
 *                 PARKED
 * </pre>
 */
public enum TransactionStatus {
    RECEIVED,
    PROCESSING,
    PARKED,
    SENT
}
