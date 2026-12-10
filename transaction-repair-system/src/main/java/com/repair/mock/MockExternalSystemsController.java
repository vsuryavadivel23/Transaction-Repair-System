package com.repair.mock;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Stand-ins for the external systems, exposed over real HTTP so the application's
 * clients exercise genuine timeouts and status codes.
 */
@RestController
@RequestMapping("/mock")
public class MockExternalSystemsController {

    private final MockExternalSystems systems;

    public MockExternalSystemsController(MockExternalSystems systems) {
        this.systems = systems;
    }

    /** The getCode API. */
    @GetMapping("/code-service/customers/{customerId}/code")
    public ResponseEntity<?> getCode(@PathVariable String customerId) throws InterruptedException {
        long latency = systems.getCodeServiceLatencyMs();
        if (latency > 0) {
            Thread.sleep(latency); // larger than the client's read timeout => client sees a timeout
        }
        if (systems.isCodeServiceOutage()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Code service temporarily unavailable"));
        }
        String code = systems.findCode(customerId);
        if (code == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "No code for customer " + customerId));
        }
        return ResponseEntity.ok(Map.of("customerId", customerId, "code", code));
    }

    /** The downstream processing system. Idempotent on the Idempotency-Key header. */
    @PostMapping("/downstream/transactions")
    public ResponseEntity<?> receive(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                     @RequestBody DownstreamPayload payload) {
        if (systems.isDownstreamOutage()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Downstream system unavailable"));
        }
        MockExternalSystems.DownstreamRecord record = systems.receive(idempotencyKey, payload.customerId(),
                payload.customerCode(), payload.amount() == null ? null : payload.amount().toPlainString());
        return ResponseEntity.status(record.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(Map.of("downstreamRef", record.downstreamRef(), "duplicate", record.duplicate()));
    }

    public record DownstreamPayload(String transactionId, String customerId, String customerCode,
                                    BigDecimal amount, String currency) {
    }
}
