package com.example.bank.resources;

import com.example.bank.api.AccountResponse;
import com.example.bank.api.CreateAccountRequest;
import com.example.bank.api.CreateAccountResponse;
import com.example.bank.api.TransactionPageResponse;
import com.example.bank.api.TransactionRequest;
import com.example.bank.api.TransactionResponse;
import com.example.bank.service.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.UUID;

@Path("/accounts")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public final class AccountResource {
    private final AccountService accountService;

    public AccountResource(AccountService accountService) {
        this.accountService = accountService;
    }

    @POST
    public Response create(@Valid @NotNull CreateAccountRequest request) {
        AccountService.CreatedAccount created;
        try {
            created = accountService.createWithOwner(request);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new BadRequestException("Invalid initial_deposit", exception);
        }
        return Response.status(Response.Status.CREATED)
                .entity(CreateAccountResponse.from(created.account(), created.customerId())).build();
    }

    @GET
    @Path("/{id}")
    public AccountResponse get(@PathParam("id") String id) {
        return AccountResponse.from(accountService.get(parseAccountId(id)));
    }

    @GET
    @Path("/{id}/transactions")
    public TransactionPageResponse transactions(@PathParam("id") String id,
                                                @DefaultValue("1") @QueryParam("page") String pageValue,
                                                @DefaultValue("20") @QueryParam("limit") String limitValue) {
        int page = parsePositiveInteger(pageValue, "page");
        int limit = Math.min(parsePositiveInteger(limitValue, "limit"), 100);
        return accountService.listTransactions(parseAccountId(id), page, limit);
    }

    @POST
    @Path("/{id}/deposit")
    public Response deposit(@PathParam("id") String id, @Valid @NotNull TransactionRequest request) {
        return transact(id, request, true);
    }

    @POST
    @Path("/{id}/withdraw")
    public Response withdraw(@PathParam("id") String id, @Valid @NotNull TransactionRequest request) {
        return transact(id, request, false);
    }

    private Response transact(String id, TransactionRequest request, boolean deposit) {
        try {
            TransactionResponse transaction = deposit
                    ? TransactionResponse.from(accountService.deposit(
                            parseAccountId(id), request.amount(), request.note()))
                    : TransactionResponse.from(accountService.withdraw(
                            parseAccountId(id), request.amount(), request.note()));
            return Response.status(Response.Status.CREATED).entity(transaction).build();
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new BadRequestException("Invalid transaction amount", exception);
        }
    }

    private static UUID parseAccountId(String id) {
        try {
            UUID accountId = UUID.fromString(id);
            if (!accountId.toString().equalsIgnoreCase(id)) {
                throw new IllegalArgumentException("Invalid UUID");
            }
            return accountId;
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("Account id must be a UUID", exception);
        }
    }

    private static int parsePositiveInteger(String value, String name) {
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new BadRequestException(name + " must be a positive integer", exception);
        }
        if (parsed < 1) {
            throw new BadRequestException(name + " must be a positive integer");
        }
        return parsed;
    }
}
