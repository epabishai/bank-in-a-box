package com.example.bank.resources;

import com.example.bank.api.AccountResponse;
import com.example.bank.api.CreateCustomerRequest;
import com.example.bank.api.CustomerResponse;
import com.example.bank.api.OpenAccountRequest;
import com.example.bank.service.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.List;
import java.util.UUID;

@Path("/customers")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public final class CustomerResource {
    private final AccountService service;

    public CustomerResource(AccountService service) {
        this.service = service;
    }

    @POST
    public Response create(@Valid @NotNull CreateCustomerRequest request) {
        return Response.status(Response.Status.CREATED).entity(service.createCustomer(request)).build();
    }

    @GET
    @Path("/{customerId}")
    public CustomerResponse get(@PathParam("customerId") String customerId) {
        return service.getCustomer(parseCustomerId(customerId));
    }

    @GET
    @Path("/{customerId}/accounts")
    public List<AccountResponse> accounts(@PathParam("customerId") String customerId) {
        return service.listCustomerAccounts(parseCustomerId(customerId));
    }

    @POST
    @Path("/{customerId}/accounts")
    public Response openAccount(@PathParam("customerId") String customerId,
                                @Valid @NotNull OpenAccountRequest request) {
        UUID id = parseCustomerId(customerId);
        try {
            return Response.status(Response.Status.CREATED)
                    .entity(AccountResponse.from(service.openAccount(id, request))).build();
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new BadRequestException("Invalid initial_deposit", exception);
        }
    }

    private static UUID parseCustomerId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException("Invalid UUID");
            }
            return id;
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("Customer id must be a UUID", exception);
        }
    }
}
