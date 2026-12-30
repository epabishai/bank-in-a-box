package com.example.bank.db;

import org.flywaydb.core.Flyway;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CustomerMigrationTest {
    @Test
    void migratesSeededV1AccountsWithoutChangingTheirData() {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16.16-alpine")) {
            postgres.start();
            var config = Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            config.target("1").load().migrate();
            Jdbi db = Jdbi.create(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            UUID id = UUID.randomUUID();
            db.useHandle(handle -> handle.createUpdate("""
                    INSERT INTO accounts (id, name, email, balance_cents, created_at)
                    VALUES (:id, 'Existing', 'Existing@example.com', 123, '2020-01-02T03:04:05Z')
                    """).bind("id", id).execute());

            config.target("2").load().migrate();

            db.useHandle(handle -> {
                assertEquals(1, handle.createQuery("""
                        SELECT count(*) FROM accounts a JOIN customers c ON a.customer_id = c.id
                        WHERE a.id = :id AND a.name = c.name AND a.email = c.email
                          AND a.created_at = c.created_at AND a.balance_cents = 123
                        """).bind("id", id).mapTo(Integer.class).one());
                assertThrows(RuntimeException.class, () -> handle.execute("""
                        INSERT INTO accounts (id, name, email, balance_cents)
                        VALUES (gen_random_uuid(), 'Unowned', 'unowned@example.com', 0)
                        """));
            });
        }
    }
}
