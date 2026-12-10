package com.repair.web.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public final class Requests {

    private Requests() {
    }

    /** What the mobile app sends. {@code clientReference} is the app-generated idempotency key. */
    public record CreateTransaction(
            @NotBlank @Size(max = 64) String clientReference,
            @NotBlank @Size(max = 64) String customerId,
            @NotNull @DecimalMin(value = "0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}", message = "must be a 3-letter ISO currency code") String currency) {
    }

    public record Release(@Size(max = 500) String comment) {
    }

    public record BulkRelease(@NotEmpty @Size(max = 200) List<@NotBlank String> transactionIds,
                              @Size(max = 500) String comment) {
    }

    public record BulkReleaseResult(String transactionId, boolean released, String message) {
    }
}
