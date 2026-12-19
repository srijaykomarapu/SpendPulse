package com.spendpulse.transaction;

import com.spendpulse.category.CategoryService.Signal;
import com.spendpulse.transaction.TransactionRepository.Direction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record TransactionInput(
        @NotNull LocalDate date,
        @NotBlank @Size(max = 200) String merchant,
        @NotNull @Digits(integer = 12, fraction = 2) @DecimalMin("0.01") BigDecimal amount,
        @NotNull Direction direction,
        @Size(max = 100) String category,
        @Size(max = 1000) String note,
        @Size(max = 50) String paymentMode,
        @Digits(integer = 12, fraction = 2) @DecimalMin("0.00") BigDecimal tax,
        @Valid @Size(max = 200) List<ItemInput> items
) {
    public TransactionInput(LocalDate date, String merchant, BigDecimal amount, Direction direction,
                            String category, String note, String paymentMode, BigDecimal tax) {
        this(date, merchant, amount, direction, category, note, paymentMode, tax, null);
    }

    public record ItemInput(
            @NotBlank @Size(max = 255) String itemName,
            @Digits(integer = 8, fraction = 2) @DecimalMin("0.01") BigDecimal quantity,
            @Digits(integer = 10, fraction = 2) @DecimalMin("0.00") BigDecimal unitPrice,
            @NotNull @Digits(integer = 10, fraction = 2) @DecimalMin("0.01") BigDecimal totalPrice,
            @Size(max = 100) String category,
            @DecimalMin("0.00") @DecimalMax("1.00") BigDecimal ocrConfidence
    ) {}

    Signal categorySignal() {
        return new Signal(merchant, note, paymentMode, direction.name());
    }

    TransactionInput withCategory(String suggestion) {
        return new TransactionInput(date, merchant, amount, direction, suggestion, note, paymentMode, tax, items);
    }

    void validateForStorage() {
        if (TransactionDeduplication.normalizeMerchant(merchant).isEmpty()) {
            throw new IllegalArgumentException("Merchant is required");
        }
        if (date.getYear() < 1 || date.getYear() > 9999) {
            throw new IllegalArgumentException("Date year must be between 1 and 9999");
        }
        for (String text : new String[] { merchant, category, note, paymentMode }) {
            if (text != null && text.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Text fields cannot contain a null character");
            }
        }
        if (items != null) {
            for (ItemInput item : items) {
                if (TransactionDeduplication.normalizeMerchant(item.itemName()).isEmpty()) {
                    throw new IllegalArgumentException("Item name is required");
                }
                if (item.itemName().indexOf('\0') >= 0
                        || (item.category() != null && item.category().indexOf('\0') >= 0)) {
                    throw new IllegalArgumentException("Item fields cannot contain a null character");
                }
                if (item.quantity() != null && item.quantity().signum() <= 0) {
                    throw new IllegalArgumentException("Item quantity must be positive");
                }
                if (item.totalPrice() == null || item.totalPrice().signum() <= 0) {
                    throw new IllegalArgumentException("Item total price must be positive");
                }
                if (item.unitPrice() != null && item.unitPrice().signum() < 0) {
                    throw new IllegalArgumentException("Item unit price cannot be negative");
                }
                if (item.ocrConfidence() != null
                        && (item.ocrConfidence().signum() < 0 || item.ocrConfidence().compareTo(BigDecimal.ONE) > 0)) {
                    throw new IllegalArgumentException("Item OCR confidence must be between 0 and 1");
                }
            }
        }
    }

    static String optional(String text) {
        if (text == null) {
            return null;
        }
        String stripped = text.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
