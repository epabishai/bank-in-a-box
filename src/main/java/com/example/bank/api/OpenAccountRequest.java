package com.example.bank.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

public record OpenAccountRequest(
        @NotBlank String name,
        @JsonProperty("initial_deposit") BigDecimal initialDeposit) {
}
