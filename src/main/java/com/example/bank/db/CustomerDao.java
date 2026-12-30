package com.example.bank.db;

import com.example.bank.core.Customer;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

import java.util.Optional;
import java.util.UUID;

@RegisterRowMapper(CustomerMapper.class)
public interface CustomerDao {
    @SqlUpdate("INSERT INTO customers (id, name, email) VALUES (:id, :name, :email)")
    int insert(@Bind("id") UUID id, @Bind("name") String name, @Bind("email") String email);

    @SqlQuery("SELECT id, name, email, created_at FROM customers WHERE id = :id")
    Optional<Customer> findById(@Bind("id") UUID id);
}
