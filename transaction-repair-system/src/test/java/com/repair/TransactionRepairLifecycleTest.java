package com.repair;

import com.fasterxml.jackson.databind.JsonNode;
import com.repair.mock.MockExternalSystems;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end tests over real HTTP: mobile intake -> getCode -> park -> release -> downstream.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TransactionRepairLifecycleTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    @Autowired
    TestRestTemplate http;

    @Autowired
    MockExternalSystems systems;

    @BeforeEach
    void resetExternalSystems() {
        systems.reset();
    }

    @Test
    void customerWithCode_isSentDownstreamWithoutParking() {
        String id = submit("CUST-1001");

        JsonNode tx = awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));
        assertThat(tx.get("customerCode").asText()).startsWith("CODE-");
        assertThat(tx.get("downstreamRef").asText()).startsWith("DS-");
        assertThat(http.getForEntity("/api/repairs/" + id, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(eventTypes(id)).containsExactly("RECEIVED", "PROCESSING_STARTED", "CODE_RETRIEVED", "SENT");
    }

    @Test
    void missingCode_isParked_thenReleasedByOperator_andDelivered() {
        String customer = "NEW-" + shortId();
        String id = submit(customer);

        // 1. Failure -> parked as DATA_MISSING, no automatic retry
        JsonNode repair = awaitRepair(id, r -> "OPEN".equals(r.get("state").asText()));
        assertThat(repair.get("failureCategory").asText()).isEqualTo("DATA_MISSING");
        assertThat(repair.get("failureCode").asText()).isEqualTo("CODE_NOT_FOUND");
        assertThat(repair.get("nextRetryAt").isNull()).isTrue();
        assertThat(repair.get("releasable").asBoolean()).isTrue();
        assertThat(status(id)).isEqualTo("PARKED");

        // 2. Support creates the code in the "Code Admin" app
        http.postForEntity("/api/simulation/codes", Map.of("customerId", customer), String.class);

        // 3. Operator releases it
        ResponseEntity<JsonNode> released = release(id, "alice", "Code created per ticket SUP-42");
        assertThat(released.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        // 4. Delivered downstream, case resolved, release audited with the operator's name
        awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));
        JsonNode resolved = awaitRepair(id, r -> "RESOLVED".equals(r.get("state").asText()));
        assertThat(resolved.get("releasedBy").asText()).isEqualTo("alice");
        assertThat(resolved.get("attemptCount").asInt()).isEqualTo(1);

        JsonNode release = findEvent(id, "MANUAL_RELEASE");
        assertThat(release).isNotNull();
        assertThat(release.get("actor").asText()).isEqualTo("alice");
        assertThat(release.get("details").asText()).contains("SUP-42");
        assertThat(eventTypes(id)).containsExactly("RECEIVED", "PROCESSING_STARTED", "PARKED",
                "MANUAL_RELEASE", "CODE_RETRIEVED", "SENT");

        // 5. A second release of the now-resolved case is refused
        assertThat(release(id, "bob", "again").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void technicalFailure_isRetriedAutomatically_onceTheApiRecovers() {
        systems.setCodeServiceOutage(true);
        String id = submit("CUST-1002");

        JsonNode repair = awaitRepair(id, r -> "OPEN".equals(r.get("state").asText()));
        assertThat(repair.get("failureCategory").asText()).isEqualTo("TECHNICAL");
        assertThat(repair.get("failureCode").asText()).isEqualTo("CODE_API_UNAVAILABLE");
        assertThat(repair.get("nextRetryAt").isNull()).isFalse();

        systems.setCodeServiceOutage(false);

        awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));
        assertThat(eventTypes(id)).contains("AUTO_RETRY").doesNotContain("MANUAL_RELEASE");
    }

    @Test
    void timeout_isClassifiedAsTechnical_andAutoRetriesStopAfterTheLimit() {
        systems.setCodeServiceLatencyMs(1_000); // client read timeout is 400 ms in tests
        String id = submit("CUST-1003");

        // max-auto-retries = 2 -> 3 failed attempts, then wait for an operator
        JsonNode exhausted = awaitRepair(id, r -> r.get("attemptCount").asInt() == 3
                && "OPEN".equals(r.get("state").asText()));
        assertThat(exhausted.get("failureCode").asText()).isEqualTo("CODE_API_TIMEOUT");
        assertThat(exhausted.get("nextRetryAt").isNull()).isTrue();
        assertThat(exhausted.get("actionRequired").asText()).contains("exhausted");
    }

    @Test
    void downstreamFailure_keepsTheCode_andDoesNotCallGetCodeAgain() {
        systems.setDownstreamOutage(true);
        String id = submit("CUST-1001");

        JsonNode repair = awaitRepair(id, r -> "OPEN".equals(r.get("state").asText()));
        assertThat(repair.get("failureCategory").asText()).isEqualTo("DOWNSTREAM");

        systems.setDownstreamOutage(false);
        release(id, "bob", "Downstream back up");
        awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));

        long codeLookups = eventTypes(id).stream().filter("CODE_RETRIEVED"::equals).count();
        assertThat(codeLookups).isEqualTo(1);
    }

    @Test
    void sameClientReference_createsOnlyOneTransaction() {
        String ref = "APP-" + UUID.randomUUID();
        Map<String, Object> body = Map.of("clientReference", ref, "customerId", "CUST-1001",
                "amount", 10, "currency", "INR");

        ResponseEntity<JsonNode> first = http.postForEntity("/api/transactions", body, JsonNode.class);
        ResponseEntity<JsonNode> retry = http.postForEntity("/api/transactions", body, JsonNode.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody().get("id").asText()).isEqualTo(first.getBody().get("id").asText());

        awaitTransaction(first.getBody().get("id").asText(), t -> "SENT".equals(t.get("status").asText()));
        assertThat(systems.downstreamRecords()).hasSize(1);
    }

    @Test
    void concurrentReleases_onlyOneWins_andDownstreamReceivesItOnce() throws Exception {
        String customer = "NEW-" + shortId();
        String id = submit(customer);
        awaitRepair(id, r -> "OPEN".equals(r.get("state").asText()));
        systems.createCode(customer);

        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Callable<HttpStatus>> calls = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String operator = "operator-" + i;
            calls.add(() -> HttpStatus.valueOf(release(id, operator, "race").getStatusCode().value()));
        }
        List<HttpStatus> statuses = new ArrayList<>();
        for (Future<HttpStatus> f : pool.invokeAll(calls)) {
            statuses.add(f.get());
        }
        pool.shutdown();

        assertThat(statuses).filteredOn(s -> s == HttpStatus.ACCEPTED).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == HttpStatus.CONFLICT).hasSize(4);

        awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));
        assertThat(systems.downstreamRecords()).filteredOn(r -> r.idempotencyKey().equals(id)).hasSize(1);
        assertThat(eventTypes(id).stream().filter("MANUAL_RELEASE"::equals).count()).isEqualTo(1);
    }

    @Test
    void releasingATransactionThatNeverFailed_isNotFound() {
        String id = submit("CUST-1001");
        awaitTransaction(id, t -> "SENT".equals(t.get("status").asText()));

        assertThat(release(id, "alice", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void release_requiresAnOperatorIdentity() {
        String id = submit("NEW-" + shortId());
        awaitRepair(id, r -> "OPEN".equals(r.get("state").asText()));

        ResponseEntity<String> response = http.postForEntity("/api/repairs/" + id + "/release",
                Map.of("comment", "anonymous"), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("X-User");
        assertThat(status(id)).isEqualTo("PARKED");
    }

    @Test
    void invalidTransaction_isRejectedAtIntake() {
        ResponseEntity<String> response = http.postForEntity("/api/transactions",
                Map.of("clientReference", "x", "customerId", "", "amount", -5, "currency", "RUPEES"), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("customerId").contains("amount").contains("currency");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private String submit(String customerId) {
        Map<String, Object> body = Map.of("clientReference", "APP-" + UUID.randomUUID(),
                "customerId", customerId, "amount", 1250.50, "currency", "INR");
        ResponseEntity<JsonNode> response = http.postForEntity("/api/transactions", body, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        return response.getBody().get("id").asText();
    }

    private ResponseEntity<JsonNode> release(String id, String operator, String comment) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User", operator);
        Map<String, Object> body = comment == null ? Map.of() : Map.of("comment", comment);
        return http.exchange("/api/repairs/" + id + "/release", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String status(String id) {
        return http.getForObject("/api/transactions/" + id, JsonNode.class).get("status").asText();
    }

    private JsonNode auditTrail(String id) {
        return http.getForObject("/api/transactions/" + id + "/audit", JsonNode.class);
    }

    private List<String> eventTypes(String id) {
        return auditTrail(id).findValuesAsText("eventType");
    }

    private JsonNode findEvent(String id, String type) {
        for (JsonNode e : auditTrail(id)) {
            if (type.equals(e.get("eventType").asText())) {
                return e;
            }
        }
        return null;
    }

    private JsonNode awaitTransaction(String id, Predicate<JsonNode> condition) {
        return await(() -> http.getForEntity("/api/transactions/" + id, JsonNode.class), condition,
                "transaction " + id);
    }

    private JsonNode awaitRepair(String id, Predicate<JsonNode> condition) {
        return await(() -> http.getForEntity("/api/repairs/" + id, JsonNode.class), condition,
                "repair case " + id);
    }

    private JsonNode await(Callable<ResponseEntity<JsonNode>> fetch, Predicate<JsonNode> condition, String what) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        JsonNode last = null;
        while (System.nanoTime() < deadline) {
            try {
                ResponseEntity<JsonNode> r = fetch.call();
                if (r.getStatusCode().is2xxSuccessful()) {
                    last = r.getBody();
                    if (condition.test(last)) {
                        return last;
                    }
                }
                Thread.sleep(50);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what + "; last state: " + last);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
