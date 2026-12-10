package com.repair.mock;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory state of the simulated external world:
 * <ul>
 *   <li>the getCode API and the "Code Admin" application where codes are created manually,</li>
 *   <li>the downstream processing system.</li>
 * </ul>
 * Toggles let a demo (or a test) make either system fail on demand.
 */
@Component
public class MockExternalSystems {

    public static final List<String> SEEDED_CUSTOMERS = List.of("CUST-1001", "CUST-1002", "CUST-1003");

    private final Map<String, String> customerCodes = new ConcurrentHashMap<>();
    private final Map<String, DownstreamRecord> downstreamByKey = new ConcurrentHashMap<>();
    private final AtomicInteger duplicatesSuppressed = new AtomicInteger();

    private volatile boolean codeServiceOutage;
    private volatile long codeServiceLatencyMs;
    private volatile boolean downstreamOutage;

    public MockExternalSystems() {
        reset();
    }

    public synchronized void reset() {
        customerCodes.clear();
        SEEDED_CUSTOMERS.forEach(this::createCode);
        downstreamByKey.clear();
        duplicatesSuppressed.set(0);
        codeServiceOutage = false;
        codeServiceLatencyMs = 0;
        downstreamOutage = false;
    }

    // ---- Code service / Code Admin ------------------------------------------------------------

    public String findCode(String customerId) {
        return customerCodes.get(customerId);
    }

    /** The "manual step in a different application" from the problem statement. */
    public String createCode(String customerId) {
        return customerCodes.computeIfAbsent(customerId,
                id -> "CODE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
    }

    public Map<String, String> codes() {
        return Map.copyOf(customerCodes);
    }

    // ---- Downstream ---------------------------------------------------------------------------

    /** Idempotent receive: the same key always yields the same reference and is stored once. */
    public DownstreamRecord receive(String idempotencyKey, String customerId, String code, String amount) {
        DownstreamRecord existing = downstreamByKey.get(idempotencyKey);
        if (existing != null) {
            duplicatesSuppressed.incrementAndGet();
            return existing.asDuplicate();
        }
        DownstreamRecord created = new DownstreamRecord(idempotencyKey,
                "DS-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                customerId, code, amount, Instant.now(), false);
        DownstreamRecord raced = downstreamByKey.putIfAbsent(idempotencyKey, created);
        if (raced != null) {
            duplicatesSuppressed.incrementAndGet();
            return raced.asDuplicate();
        }
        return created;
    }

    public List<DownstreamRecord> downstreamRecords() {
        List<DownstreamRecord> list = new ArrayList<>(downstreamByKey.values());
        list.sort((a, b) -> b.receivedAt().compareTo(a.receivedAt()));
        return list;
    }

    public int duplicatesSuppressed() {
        return duplicatesSuppressed.get();
    }

    // ---- Toggles ------------------------------------------------------------------------------

    public boolean isCodeServiceOutage() { return codeServiceOutage; }
    public void setCodeServiceOutage(boolean outage) { this.codeServiceOutage = outage; }
    public long getCodeServiceLatencyMs() { return codeServiceLatencyMs; }
    public void setCodeServiceLatencyMs(long latencyMs) { this.codeServiceLatencyMs = Math.max(0, latencyMs); }
    public boolean isDownstreamOutage() { return downstreamOutage; }
    public void setDownstreamOutage(boolean outage) { this.downstreamOutage = outage; }

    public record DownstreamRecord(String idempotencyKey, String downstreamRef, String customerId,
                                   String customerCode, String amount, Instant receivedAt, boolean duplicate) {
        DownstreamRecord asDuplicate() {
            return new DownstreamRecord(idempotencyKey, downstreamRef, customerId, customerCode, amount, receivedAt, true);
        }
    }
}
