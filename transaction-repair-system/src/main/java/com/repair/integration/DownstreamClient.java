package com.repair.integration;

import com.repair.domain.Transaction;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;

/**
 * Sends a completed transaction to the downstream system.
 * The transaction id is sent as the {@code Idempotency-Key}, so a resend after a crash,
 * timeout or duplicate release is recognised downstream and not processed twice.
 */
@Component
public class DownstreamClient {

    private final HttpClients clients;

    public DownstreamClient(HttpClients clients) {
        this.clients = clients;
    }

    /** @return the downstream system's reference for the transaction */
    public String send(Transaction tx) {
        DownstreamRequest request = new DownstreamRequest(
                tx.getId(), tx.getCustomerId(), tx.getCustomerCode(), tx.getAmount(), tx.getCurrency());
        try {
            DownstreamResponse response = clients.downstream().post()
                    .uri("/mock/downstream/transactions")
                    .header("Idempotency-Key", tx.getId())
                    .body(request)
                    .retrieve()
                    .body(DownstreamResponse.class);
            if (response == null || response.downstreamRef() == null) {
                throw new DownstreamException("DOWNSTREAM_BAD_RESPONSE", "Downstream returned no reference", null);
            }
            return response.downstreamRef();
        } catch (RestClientException e) {
            throw new DownstreamException("DOWNSTREAM_UNAVAILABLE", "Downstream call failed: " + e.getMessage(), e);
        }
    }

    public record DownstreamRequest(String transactionId, String customerId, String customerCode,
                                    BigDecimal amount, String currency) {
    }

    public record DownstreamResponse(String downstreamRef, boolean duplicate) {
    }
}
