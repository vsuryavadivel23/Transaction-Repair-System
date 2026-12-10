package com.repair.service;

/** The requested state change is not allowed from the current state (e.g. releasing twice). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
