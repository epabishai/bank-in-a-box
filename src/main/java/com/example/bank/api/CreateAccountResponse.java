package com.example.bank.api;

import com.example.bank.core.Account;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record CreateAccountResponse(UUID id, UUID customerId, String name, String email,
                                    BigDecimal balance, BigDecimal availableBalance, Instant createdAt) {
    public static CreateAccountResponse from(Account account, UUID customerId) {
        BigDecimal balance = account.balance().toBigDecimal();
        return new CreateAccountResponse(account.id(), customerId, account.name(), account.email(),
                balance, balance, account.createdAt());
    }
}
