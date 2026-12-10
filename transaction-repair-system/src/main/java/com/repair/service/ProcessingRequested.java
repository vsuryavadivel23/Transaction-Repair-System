package com.repair.service;

/**
 * Published inside the DB transaction that made a transaction eligible for processing.
 * It is only acted on after that transaction commits (see {@link ProcessingDispatcher}).
 */
public record ProcessingRequested(String transactionId, String trigger) {
}
