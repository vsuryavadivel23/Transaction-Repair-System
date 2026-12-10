package com.repair.web;

import com.repair.domain.AuditEvent;
import com.repair.domain.TransactionStatus;
import com.repair.repository.TransactionRepository;
import com.repair.service.AuditService;
import com.repair.service.NotFoundException;
import com.repair.service.TransactionIntakeService;
import com.repair.web.dto.Requests;
import com.repair.web.dto.TransactionView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class TransactionController {

    private final TransactionIntakeService intake;
    private final TransactionRepository transactions;
    private final AuditService audit;

    public TransactionController(TransactionIntakeService intake, TransactionRepository transactions,
                                 AuditService audit) {
        this.intake = intake;
        this.transactions = transactions;
        this.audit = audit;
    }

    /**
     * Entry point used by the mobile app. Returns 202 Accepted immediately: the getCode call and the
     * downstream hand-off run asynchronously. A repeated clientReference returns 200 with the original.
     */
    @PostMapping("/transactions")
    public ResponseEntity<TransactionView> create(@Valid @RequestBody Requests.CreateTransaction request) {
        var result = intake.receive(request.clientReference().trim(), request.customerId().trim(),
                request.amount(), request.currency());
        return ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(TransactionView.of(result.transaction()));
    }

    @GetMapping("/transactions")
    public List<TransactionView> list(@RequestParam(required = false) TransactionStatus status) {
        var list = status == null
                ? transactions.findTop200ByOrderByCreatedAtDesc()
                : transactions.findTop200ByStatusOrderByCreatedAtDesc(status);
        return list.stream().map(TransactionView::of).toList();
    }

    @GetMapping("/transactions/{id}")
    public TransactionView get(@PathVariable String id) {
        return transactions.findById(id).map(TransactionView::of)
                .orElseThrow(() -> new NotFoundException("Transaction " + id + " not found"));
    }

    /** Full audit trail of one transaction: who did what, when, and the resulting status. */
    @GetMapping("/transactions/{id}/audit")
    public List<AuditEvent> auditTrail(@PathVariable String id) {
        if (!transactions.existsById(id)) {
            throw new NotFoundException("Transaction " + id + " not found");
        }
        return audit.history(id);
    }

    /** Most recent audit events across all transactions. */
    @GetMapping("/audit")
    public List<AuditEvent> recentAudit() {
        return audit.recent();
    }
}
