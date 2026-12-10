package com.repair.web;

import com.repair.domain.FailureCategory;
import com.repair.domain.ParkState;
import com.repair.service.RepairQueryService;
import com.repair.service.RepairService;
import com.repair.web.dto.RepairCaseView;
import com.repair.web.dto.Requests;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Support-team API for the parking lot.
 *
 * <p>The operator is identified by the {@code X-User} header. In production this would come from
 * the authenticated principal (SSO / JWT) rather than a header; it is kept explicit here so the
 * proof of concept runs without an identity provider.</p>
 */
@RestController
@RequestMapping("/api/repairs")
@Validated
public class RepairController {

    static final String USER_HEADER = "X-User";

    private final RepairService repairs;
    private final RepairQueryService queries;

    public RepairController(RepairService repairs, RepairQueryService queries) {
        this.repairs = repairs;
        this.queries = queries;
    }

    /**
     * @param view {@code active} (default: OPEN, RETRYING, RELEASED), {@code open}, or {@code all} (includes RESOLVED)
     */
    @GetMapping
    public List<RepairCaseView> list(@RequestParam(defaultValue = "active") String view,
                                     @RequestParam(required = false) FailureCategory category,
                                     @RequestParam(required = false) String customerId) {
        List<ParkState> states = switch (view.toLowerCase()) {
            case "open" -> List.of(ParkState.OPEN);
            case "all" -> List.of(ParkState.values());
            default -> List.of(ParkState.OPEN, ParkState.RETRYING, ParkState.RELEASED);
        };
        return queries.list(states, category, customerId);
    }

    @GetMapping("/summary")
    public Map<FailureCategory, Long> summary() {
        return queries.openSummary();
    }

    @GetMapping("/{transactionId}")
    public RepairCaseView get(@PathVariable String transactionId) {
        return queries.get(transactionId);
    }

    @PostMapping("/{transactionId}/release")
    public ResponseEntity<RepairCaseView> release(
            @PathVariable String transactionId,
            @RequestHeader(USER_HEADER) @NotBlank @Size(max = 100) String operator,
            @Valid @RequestBody(required = false) Requests.Release body) {
        repairs.release(transactionId, operator.trim(), body == null ? null : body.comment());
        return ResponseEntity.accepted().body(queries.get(transactionId));
    }

    /** Release several cases at once, e.g. all DATA_MISSING cases of a customer after their code was created. */
    @PostMapping("/release")
    public List<Requests.BulkReleaseResult> releaseMany(
            @RequestHeader(USER_HEADER) @NotBlank @Size(max = 100) String operator,
            @Valid @RequestBody Requests.BulkRelease body) {
        List<Requests.BulkReleaseResult> results = new ArrayList<>();
        for (String id : body.transactionIds()) {
            try {
                repairs.release(id, operator.trim(), body.comment());
                results.add(new Requests.BulkReleaseResult(id, true, "Released"));
            } catch (RuntimeException e) {
                results.add(new Requests.BulkReleaseResult(id, false, e.getMessage()));
            }
        }
        return results;
    }
}
