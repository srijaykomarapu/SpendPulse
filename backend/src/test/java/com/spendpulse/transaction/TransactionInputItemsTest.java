package com.spendpulse.transaction;

import com.spendpulse.transaction.TransactionInput.ItemInput;
import com.spendpulse.transaction.TransactionRepository.Direction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TransactionInputItemsTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 1);

    private TransactionInput withItems(List<ItemInput> items) {
        return new TransactionInput(DATE, "DMart", new BigDecimal("60.00"), Direction.EXPENSE,
                null, null, null, null, items);
    }

    @Test
    void validItemsPassValidation() {
        var input = withItems(List.of(new ItemInput("Amul Taaza Milk 1L", new BigDecimal("2"),
                new BigDecimal("30.00"), new BigDecimal("60.00"), "Food", new BigDecimal("0.905"))));
        assertDoesNotThrow(input::validateForStorage);
    }

    @Test
    void zeroTotalOrQuantityIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> withItems(List.of(
                new ItemInput("Milk", BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ZERO, null, null)))
                .validateForStorage());
        assertThrows(IllegalArgumentException.class, () -> withItems(List.of(
                new ItemInput("Milk", BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.TEN, null, null)))
                .validateForStorage());
    }

    @Test
    void blankNameAndOutOfRangeConfidenceAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> withItems(List.of(
                new ItemInput("  ", BigDecimal.ONE, null, BigDecimal.TEN, null, null))).validateForStorage());
        assertThrows(IllegalArgumentException.class, () -> withItems(List.of(
                new ItemInput("Milk", BigDecimal.ONE, null, BigDecimal.TEN, null, new BigDecimal("1.50"))))
                .validateForStorage());
    }
}
