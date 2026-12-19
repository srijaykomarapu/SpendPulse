package com.spendpulse.transaction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in database test. Create a disposable PostgreSQL database, apply
 * {@code src/main/resources/schema.sql} once, then run with:
 * SPENDPULSE_TEST_DB=true and SPENDPULSE_TEST_DB_URL / _USER / _PASSWORD set.
 */
@EnabledIfEnvironmentVariable(named = "SPENDPULSE_TEST_DB", matches = "true")
class TransactionRepositoryIntegrationTest {
    private JdbcTemplate jdbc;
    private TransactionRepository repository;
    private UUID firstUser;
    private UUID secondUser;

    @BeforeEach
    void setUp() {
        var source = new DriverManagerDataSource(requiredEnv("SPENDPULSE_TEST_DB_URL"),
                requiredEnv("SPENDPULSE_TEST_DB_USER"), requiredEnv("SPENDPULSE_TEST_DB_PASSWORD"));
        jdbc = new JdbcTemplate(source);
        repository = new TransactionRepository(jdbc);
        firstUser = UUID.randomUUID();
        secondUser = UUID.randomUUID();
        for (UUID user : new UUID[] { firstUser, secondUser }) {
            jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, ?, 'test-hash')",
                    user, user + "@example.test");
        }
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM users WHERE id IN (?, ?)", firstUser, secondUser);
    }

    @Test
    void duplicateIsIgnoredForOneUserButIndependentForAnother() {
        LocalDate date = LocalDate.of(2026, 12, 1);
        String merchant = "Phase6 Store " + UUID.randomUUID();
        assertTrue(repository.insertIfNew(firstUser, date, new BigDecimal("125.0"), merchant,
                TransactionRepository.Direction.EXPENSE));
        assertFalse(repository.insertIfNew(firstUser, date, new BigDecimal("125.00"),
                "  " + merchant.toUpperCase(Locale.ROOT) + "\t", TransactionRepository.Direction.EXPENSE));
        assertTrue(repository.insertIfNew(secondUser, date, new BigDecimal("125"), merchant,
                TransactionRepository.Direction.EXPENSE));
    }

    @Test
    void itemsPersistSearchByNameAndStayScopedToUser() {
        var input = new TransactionInput(LocalDate.of(2026, 12, 1), "DMart " + UUID.randomUUID(),
                new BigDecimal("60.00"), TransactionRepository.Direction.EXPENSE, null, null, null, null,
                java.util.List.of(new TransactionInput.ItemInput("Amul Taaza Milk 1L", new BigDecimal("2"),
                        new BigDecimal("30.00"), new BigDecimal("60.00"), "Food", new BigDecimal("0.90"))));
        var entry = repository.insert(firstUser, input, TransactionRepository.Source.MANUAL, null, null)
                .orElseThrow();
        var items = repository.itemsFor(firstUser, java.util.List.of(entry.id())).get(entry.id());
        org.junit.jupiter.api.Assertions.assertEquals(1, items.size());
        org.junit.jupiter.api.Assertions.assertEquals("Amul Taaza Milk 1L", items.getFirst().itemName());
        assertTrue(repository.itemsFor(secondUser, java.util.List.of(entry.id())).isEmpty());

        var found = repository.list(firstUser, new TransactionRepository.Filters("milk", null, null, null, null, 0, 20));
        org.junit.jupiter.api.Assertions.assertEquals(1, found.total());
        var hidden = repository.list(secondUser, new TransactionRepository.Filters("milk", null, null, null, null, 0, 20));
        org.junit.jupiter.api.Assertions.assertEquals(0, hidden.total());
    }

    @Test
    void receiptUploadCannotBelongToAnotherUser() {
        UUID receipt = repository.recordReceipt(firstUser, "paper.png", "image/png");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO transactions
                    (user_id, transaction_date, merchant, normalized_merchant, amount, direction,
                     dedup_hash, receipt_upload_id)
                VALUES (?, CURRENT_DATE, 'Smoke', 'smoke', 100, 'EXPENSE', ?, ?)
                """, secondUser, "a".repeat(64), receipt));
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required for the opt-in database test");
        }
        return value;
    }
}
