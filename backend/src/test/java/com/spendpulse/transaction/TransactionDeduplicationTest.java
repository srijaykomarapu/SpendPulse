package com.spendpulse.transaction;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TransactionDeduplicationTest {
    private static final UUID USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);

    @Test
    void normalizesCaseUnicodeAndWhitespace() {
        assertEquals("café market", TransactionDeduplication.normalizeMerchant("  CAFÉ\t Market  "));
    }

    @Test
    void hashIgnoresAmountScaleAndMerchantFormatting() {
        String first = TransactionDeduplication.hash(USER, DATE, new BigDecimal("125.0"), "Café Market");
        String second = TransactionDeduplication.hash(USER, DATE, new BigDecimal("125.00"), "  CAFÉ  market ");
        assertEquals(first, second);
    }

    @Test
    void hashChangesWithUserDateAmountOrMerchant() {
        String base = TransactionDeduplication.hash(USER, DATE, new BigDecimal("125.00"), "Café Market");
        assertNotEquals(base, TransactionDeduplication.hash(UUID.randomUUID(), DATE, new BigDecimal("125.00"), "Café Market"));
        assertNotEquals(base, TransactionDeduplication.hash(USER, DATE.plusDays(1), new BigDecimal("125.00"), "Café Market"));
        assertNotEquals(base, TransactionDeduplication.hash(USER, DATE, new BigDecimal("126.00"), "Café Market"));
        assertNotEquals(base, TransactionDeduplication.hash(USER, DATE, new BigDecimal("125.00"), "Book Store"));
    }

    @Test
    void emptyMerchantIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> TransactionDeduplication.hash(USER, DATE, BigDecimal.ONE, "   "));
    }
}
