package com.repair.service;

import com.repair.config.RetryProperties;
import com.repair.domain.FailureCategory;
import com.repair.domain.ParkState;
import com.repair.domain.ParkedTransaction;
import com.repair.domain.Transaction;
import com.repair.repository.ParkedTransactionRepository;
import com.repair.repository.TransactionRepository;
import com.repair.web.dto.RepairCaseView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Read side of the repair queue, shaped for the support team. */
@Service
@Transactional(readOnly = true)
public class RepairQueryService {

    private final ParkedTransactionRepository parked;
    private final TransactionRepository transactions;
    private final RetryProperties retry;

    public RepairQueryService(ParkedTransactionRepository parked, TransactionRepository transactions,
                              RetryProperties retry) {
        this.parked = parked;
        this.transactions = transactions;
        this.retry = retry;
    }

    public List<RepairCaseView> list(List<ParkState> states, FailureCategory category, String customerId) {
        List<ParkedTransaction> cases = parked.findByStateInOrderByLastFailedAtDesc(states).stream()
                .filter(p -> category == null || p.getFailureCategory() == category)
                .toList();
        Map<String, Transaction> txById = transactions
                .findAllById(cases.stream().map(ParkedTransaction::getTransactionId).toList()).stream()
                .collect(Collectors.toMap(Transaction::getId, Function.identity()));
        return cases.stream()
                .filter(p -> customerId == null || customerId.isBlank()
                        || customerId.equalsIgnoreCase(txById.get(p.getTransactionId()).getCustomerId()))
                .map(p -> RepairCaseView.of(p, txById.get(p.getTransactionId()), retry.maxAutoRetries()))
                .toList();
    }

    public RepairCaseView get(String transactionId) {
        ParkedTransaction p = parked.findByTransactionId(transactionId)
                .orElseThrow(() -> new NotFoundException("No repair case for transaction " + transactionId));
        Transaction tx = transactions.findById(transactionId).orElseThrow();
        return RepairCaseView.of(p, tx, retry.maxAutoRetries());
    }

    /** Count of open cases per failure category, for the dashboard header. */
    public Map<FailureCategory, Long> openSummary() {
        Map<FailureCategory, Long> summary = new EnumMap<>(FailureCategory.class);
        for (FailureCategory c : FailureCategory.values()) {
            summary.put(c, 0L);
        }
        parked.findByStateInOrderByLastFailedAtDesc(List.of(ParkState.OPEN))
                .forEach(p -> summary.merge(p.getFailureCategory(), 1L, Long::sum));
        return summary;
    }
}
