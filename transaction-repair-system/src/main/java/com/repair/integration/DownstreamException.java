package com.repair.integration;

/** The downstream system did not accept the transaction. */
public class DownstreamException extends RuntimeException {

    private final String failureCode;

    public DownstreamException(String failureCode, String message, Throwable cause) {
        super(message, cause);
        this.failureCode = failureCode;
    }

    public String getFailureCode() { return failureCode; }
}
