package com.repair.domain;

/** Why a transaction was parked. Drives both the retry policy and the hint shown to the support team. */
public enum FailureCategory {
    /** getCode API unavailable, timed out or returned 5xx. Transient: retried automatically. */
    TECHNICAL(true),
    /** Customer has no code yet. Needs a manual step in another application, so never auto-retried. */
    DATA_MISSING(false),
    /** Code was obtained but the downstream system rejected / did not answer. Transient: retried automatically. */
    DOWNSTREAM(true);

    private final boolean autoRetryable;

    FailureCategory(boolean autoRetryable) {
        this.autoRetryable = autoRetryable;
    }

    public boolean isAutoRetryable() {
        return autoRetryable;
    }
}
