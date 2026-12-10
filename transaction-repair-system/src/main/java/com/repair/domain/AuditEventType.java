package com.repair.domain;

public enum AuditEventType {
    RECEIVED,
    PROCESSING_STARTED,
    CODE_RETRIEVED,
    PARKED,
    AUTO_RETRY,
    MANUAL_RELEASE,
    SENT
}
