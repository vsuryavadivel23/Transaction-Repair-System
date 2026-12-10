package com.repair.repository;

import com.repair.domain.AuditEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditEventRepository extends JpaRepository<AuditEvent, Long> {

    List<AuditEvent> findByTransactionIdOrderByIdAsc(String transactionId);

    List<AuditEvent> findTop200ByOrderByIdDesc();
}
