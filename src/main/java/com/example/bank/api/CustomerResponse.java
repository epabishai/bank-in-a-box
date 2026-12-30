package com.example.bank.api;

import com.example.bank.core.Customer;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CustomerResponse(UUID id, String name, String email, Instant createdAt,
                               List<AccountResponse> accounts) {
    public static CustomerResponse from(Customer customer, List<AccountResponse> accounts) {
        return new CustomerResponse(customer.id(), customer.name(), customer.email(), customer.createdAt(), accounts);
    }
}
