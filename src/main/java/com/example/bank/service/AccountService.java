package com.example.bank.service;

import com.example.bank.api.CreateAccountRequest;
import com.example.bank.api.CreateCustomerRequest;
import com.example.bank.api.OpenAccountRequest;
import com.example.bank.api.AccountResponse;
import com.example.bank.api.CustomerResponse;
import com.example.bank.api.TransactionPageResponse;
import com.example.bank.core.Account;
import com.example.bank.core.Customer;
import com.example.bank.core.Money;
import com.example.bank.core.Transaction;
import com.example.bank.core.TransactionType;
import com.example.bank.db.AccountDao;
import com.example.bank.db.CustomerDao;
import com.example.bank.db.TransactionDao;
import com.example.bank.errors.AccountNotFoundException;
import com.example.bank.errors.CustomerNotFoundException;
import com.example.bank.errors.EmailAlreadyExistsException;
import com.example.bank.errors.InsufficientFundsException;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.Handle;
import org.postgresql.util.PSQLException;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;

public final class AccountService {
    private static final String EMAIL_UNIQUE_INDEX = "idx_customers_email_lower";
    private final Jdbi jdbi;

    public AccountService(Jdbi jdbi) {
        this.jdbi = jdbi;
    }

    public Account create(CreateAccountRequest request) {
        return createWithOwner(request).account();
    }

    public record CreatedAccount(Account account, UUID customerId) {}

    public CreatedAccount createWithOwner(CreateAccountRequest request) {
        long initialDeposit = initialDepositCents(request.initialDeposit());
        UUID customerId = UUID.randomUUID();
        try {
            return jdbi.inTransaction(handle -> {
                handle.attach(CustomerDao.class).insert(customerId, request.name(), request.email());
                return new CreatedAccount(insertAccount(handle, customerId, request.name(),
                        request.email(), initialDeposit), customerId);
            });
        } catch (RuntimeException exception) {
            if (isDuplicateEmail(exception)) {
                throw new EmailAlreadyExistsException();
            }
            throw exception;
        }
    }

    public CustomerResponse createCustomer(CreateCustomerRequest request) {
        UUID id = UUID.randomUUID();
        try {
            return jdbi.inTransaction(handle -> {
                CustomerDao customers = handle.attach(CustomerDao.class);
                customers.insert(id, request.name(), request.email());
                return CustomerResponse.from(customers.findById(id).orElseThrow(), List.of());
            });
        } catch (RuntimeException exception) {
            if (isDuplicateEmail(exception)) {
                throw new EmailAlreadyExistsException();
            }
            throw exception;
        }
    }

    public CustomerResponse getCustomer(UUID customerId) {
        return jdbi.withHandle(handle -> {
            Customer customer = handle.attach(CustomerDao.class).findById(customerId)
                    .orElseThrow(CustomerNotFoundException::new);
            return CustomerResponse.from(customer, accountResponses(handle, customerId));
        });
    }

    public List<AccountResponse> listCustomerAccounts(UUID customerId) {
        return jdbi.withHandle(handle -> {
            handle.attach(CustomerDao.class).findById(customerId).orElseThrow(CustomerNotFoundException::new);
            return accountResponses(handle, customerId);
        });
    }

    public Account openAccount(UUID customerId, OpenAccountRequest request) {
        long initialDeposit = initialDepositCents(request.initialDeposit());
        return jdbi.inTransaction(handle -> {
            Customer customer = handle.attach(CustomerDao.class).findById(customerId)
                    .orElseThrow(CustomerNotFoundException::new);
            return insertAccount(handle, customerId, request.name(), customer.email(), initialDeposit);
        });
    }

    private static List<AccountResponse> accountResponses(Handle handle, UUID customerId) {
        return handle.attach(AccountDao.class).findByCustomerId(customerId).stream()
                .map(AccountResponse::from).toList();
    }

    private static Account insertAccount(Handle handle, UUID customerId, String name, String email,
                                         long initialDeposit) {
        UUID id = UUID.randomUUID();
        AccountDao accounts = handle.attach(AccountDao.class);
        accounts.insert(id, customerId, name, email, initialDeposit);
        if (initialDeposit > 0) {
            handle.attach(TransactionDao.class)
                    .insert(UUID.randomUUID(), id, TransactionType.DEPOSIT, initialDeposit, null);
        }
        return accounts.findById(id).orElseThrow(AccountNotFoundException::new);
    }

    public Account get(UUID id) {
        return jdbi.withHandle(handle -> handle.attach(AccountDao.class).findById(id)
                .orElseThrow(AccountNotFoundException::new));
    }

    public TransactionPageResponse listTransactions(UUID accountId, int page, int limit) {
        return jdbi.withHandle(handle -> {
            AccountDao accounts = handle.attach(AccountDao.class);
            accounts.findById(accountId).orElseThrow(AccountNotFoundException::new);
            TransactionDao transactions = handle.attach(TransactionDao.class);
            long total = transactions.countByAccount(accountId);
            long offset = (page - 1L) * limit;
            return TransactionPageResponse.from(
                    transactions.listByAccount(accountId, limit, offset), page, limit, total);
        });
    }

    public Transaction deposit(UUID accountId, BigDecimal amount, String note) {
        return transact(accountId, amount, note, TransactionType.DEPOSIT);
    }

    public Transaction withdraw(UUID accountId, BigDecimal amount, String note) {
        return transact(accountId, amount, note, TransactionType.WITHDRAWAL);
    }

    private Transaction transact(UUID accountId, BigDecimal amount, String note, TransactionType type) {
        long amountCents = transactionAmountCents(amount);
        UUID transactionId = UUID.randomUUID();
        return jdbi.inTransaction(handle -> {
            AccountDao accounts = handle.attach(AccountDao.class);
            int updated = type == TransactionType.DEPOSIT
                    ? accounts.credit(accountId, amountCents)
                    : accounts.debit(accountId, amountCents);
            if (updated == 0) {
                if (accounts.findById(accountId).isEmpty()) {
                    throw new AccountNotFoundException();
                }
                throw new InsufficientFundsException();
            }
            TransactionDao transactions = handle.attach(TransactionDao.class);
            transactions.insert(transactionId, accountId, type, amountCents, note);
            return transactions.findById(transactionId).orElseThrow();
        });
    }

    private static long transactionAmountCents(BigDecimal amount) {
        if (amount == null) {
            throw new IllegalArgumentException("Amount is required");
        }
        long cents = Money.fromBigDecimal(amount).cents();
        if (cents <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero");
        }
        return cents;
    }

    private static long initialDepositCents(BigDecimal initialDeposit) {
        if (initialDeposit == null) {
            return 0;
        }
        long cents = Money.fromBigDecimal(initialDeposit).cents();
        if (cents < 0) {
            throw new IllegalArgumentException("Initial deposit cannot be negative");
        }
        return cents;
    }

    private static boolean isDuplicateEmail(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException postgresException
                    && "23505".equals(postgresException.getSQLState())
                    && postgresException.getServerErrorMessage() != null
                    && EMAIL_UNIQUE_INDEX.equals(postgresException.getServerErrorMessage().getConstraint())) {
                return true;
            }
        }
        return false;
    }
}
