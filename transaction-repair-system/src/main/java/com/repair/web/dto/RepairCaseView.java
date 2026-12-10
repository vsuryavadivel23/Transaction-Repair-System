package com.repair.web.dto;

import com.repair.domain.FailureCategory;
import com.repair.domain.ParkState;
import com.repair.domain.ParkedTransaction;
import com.repair.domain.Transaction;
import com.repair.domain.TransactionStatus;

import java.math.BigDecimal;
import java.time.Instant;

/** One row of the support team's repair queue: the failure, its history and what to do about it. */
public record RepairCaseView(
        String transactionId,
        String clientReference,
        String customerId,
        BigDecimal amount,
        String currency,
        TransactionStatus transactionStatus,
        ParkState state,
        FailureCategory failureCategory,
        String failureCode,
        String failureMessage,
        int attemptCount,
        int autoRetryCount,
        Instant nextRetryAt,
        Instant firstParkedAt,
        Instant lastFailedAt,
        int releaseCount,
        String releasedBy,
        Instant releasedAt,
        String releaseComment,
        Instant resolvedAt,
        boolean releasable,
        String actionRequired) {

    public static RepairCaseView of(ParkedTransaction p, Transaction tx, int maxAutoRetries) {
        boolean releasable = p.getState() == ParkState.OPEN && tx.getStatus() == TransactionStatus.PARKED;
        return new RepairCaseView(
                tx.getId(), tx.getClientReference(), tx.getCustomerId(), tx.getAmount(), tx.getCurrency(),
                tx.getStatus(), p.getState(), p.getFailureCategory(), p.getFailureCode(), p.getFailureMessage(),
                p.getAttemptCount(), p.getAutoRetryCount(), p.getNextRetryAt(), p.getFirstParkedAt(),
                p.getLastFailedAt(), p.getReleaseCount(), p.getReleasedBy(), p.getReleasedAt(),
                p.getReleaseComment(), p.getResolvedAt(), releasable, actionFor(p, tx, maxAutoRetries));
    }

    private static String actionFor(ParkedTransaction p, Transaction tx, int maxAutoRetries) {
        return switch (p.getState()) {
            case RESOLVED -> "None - delivered downstream (" + tx.getDownstreamRef() + ")";
            case RETRYING -> "None - automatic retry in progress";
            case RELEASED -> "None - re-processing after release by " + p.getReleasedBy();
            case OPEN -> switch (p.getFailureCategory()) {
                case DATA_MISSING -> "Create the code for customer " + tx.getCustomerId()
                        + " in the Code Admin application, then release";
                case TECHNICAL, DOWNSTREAM -> p.getNextRetryAt() != null
                        ? "Optional - automatic retry " + (p.getAutoRetryCount() + 1) + "/" + maxAutoRetries
                          + " scheduled; release now to retry immediately"
                        : "Automatic retries exhausted - confirm the " + (p.getFailureCategory() == FailureCategory.TECHNICAL
                          ? "getCode API" : "downstream system") + " is healthy, then release";
            };
        };
    }
}
