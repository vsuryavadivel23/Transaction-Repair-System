package com.repair.integration;

import com.repair.domain.FailureCategory;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Client for the external getCode API. Its main job beyond the HTTP call is to
 * <b>classify</b> failures, because the category decides what happens next:
 * <ul>
 *   <li>404 / empty code  -> {@link FailureCategory#DATA_MISSING}: someone must create the code first</li>
 *   <li>timeout, I/O, 5xx, 429 -> {@link FailureCategory#TECHNICAL}: retry later</li>
 * </ul>
 */
@Component
public class CodeServiceClient {

    private final HttpClients clients;

    public CodeServiceClient(HttpClients clients) {
        this.clients = clients;
    }

    public String getCode(String customerId) {
        CodeResponse response;
        try {
            response = clients.codeService().get()
                    .uri("/mock/code-service/customers/{customerId}/code", customerId)
                    .retrieve()
                    .body(CodeResponse.class);
        } catch (HttpStatusCodeException e) {
            throw classify(customerId, e);
        } catch (ResourceAccessException e) {
            throw new CodeLookupException(FailureCategory.TECHNICAL, "CODE_API_TIMEOUT",
                    "getCode API did not respond (timeout / connection error): " + e.getMessage(), e);
        }

        if (response == null || response.code() == null || response.code().isBlank()) {
            throw new CodeLookupException(FailureCategory.DATA_MISSING, "CODE_EMPTY",
                    "getCode returned no code for customer " + customerId, null);
        }
        return response.code();
    }

    private CodeLookupException classify(String customerId, HttpStatusCodeException e) {
        HttpStatusCode status = e.getStatusCode();
        if (status.value() == 404) {
            return new CodeLookupException(FailureCategory.DATA_MISSING, "CODE_NOT_FOUND",
                    "Customer " + customerId + " has no code. Create it in the Code Admin application, then release.", e);
        }
        if (status.is5xxServerError() || status.value() == 429) {
            return new CodeLookupException(FailureCategory.TECHNICAL, "CODE_API_UNAVAILABLE",
                    "getCode API returned HTTP " + status.value(), e);
        }
        // Other 4xx: not missing data, so treat as technical. Auto-retries are bounded, after which it waits for an operator.
        return new CodeLookupException(FailureCategory.TECHNICAL, "CODE_API_REJECTED",
                "getCode API rejected the request with HTTP " + status.value(), e);
    }

    public record CodeResponse(String customerId, String code) {
    }
}
