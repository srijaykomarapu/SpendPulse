package com.spendpulse.transaction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

public final class TransactionDeduplication {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private TransactionDeduplication() {}

    public static String normalizeMerchant(String merchant) {
        String normalized = Normalizer.normalize(merchant, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return WHITESPACE.matcher(normalized).replaceAll(" ").strip();
    }

    public static String hash(UUID userId, LocalDate date, BigDecimal amount, String merchant) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(date, "date");
        String canonicalAmount = amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
        String normalizedMerchant = normalizeMerchant(merchant);
        if (normalizedMerchant.isEmpty()) {
            throw new IllegalArgumentException("Merchant is required");
        }
        String input = String.join("\n", userId.toString(), date.toString(), canonicalAmount, normalizedMerchant);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
