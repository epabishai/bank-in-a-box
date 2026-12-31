package com.example.bank.errors;

public final class CustomerNotFoundException extends DomainException {
    @Override int status() { return 404; }
    @Override ApiError error() { return new ApiError("Customer not found.", "CUSTOMER_NOT_FOUND"); }
}
