package com.repair.integration;

import com.repair.domain.FailureCategory;

/** getCode failed. The category tells the caller whether retrying can help. */
public class CodeLookupException extends RuntimeException {

    private final FailureCategory category;
    private final String failureCode;

    public CodeLookupException(FailureCategory category, String failureCode, String message, Throwable cause) {
        super(message, cause);
        this.category = category;
        this.failureCode = failureCode;
    }

    public FailureCategory getCategory() { return category; }
    public String getFailureCode() { return failureCode; }
}
