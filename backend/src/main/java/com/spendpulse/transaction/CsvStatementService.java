package com.spendpulse.transaction;

import com.spendpulse.category.CategoryService;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.spendpulse.transaction.TransactionRepository.Direction;
import static com.spendpulse.transaction.TransactionRepository.Source;

@Service
class CsvStatementService {
    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true)
            .setIgnoreSurroundingSpaces(true).setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get();
    private static final int MAX_ROWS = 5_000;
    private static final int MAX_ERRORS = 50;
    private static final Pattern MONEY = Pattern.compile(
            "[+-]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,2}(?:,[0-9]{2})*,[0-9]{3})(?:\\.[0-9]+)?");

    private final TransactionRepository transactions;
    private final Validator validator;
    private final CategoryService categories;

    CsvStatementService(TransactionRepository transactions, Validator validator, CategoryService categories) {
        this.transactions = transactions;
        this.validator = validator;
        this.categories = categories;
    }

    Preview preview(MultipartFile file) {
        try (var reader = open(file); var parser = FORMAT.parse(reader)) {
            return new Preview(headers(parser));
        } catch (IOException | IllegalArgumentException exception) {
            throw invalidCsv();
        }
    }

    @Transactional
    ImportResult importStatement(UUID userId, MultipartFile file, Mapping mapping) {
        ReviewResult review = review(file, mapping);
        var valid = new ArrayList<>(review.items());
        // Concurrent imports acquire duplicate-key locks in the same order.
        valid.sort(Comparator.comparing(TransactionInput::date).thenComparing(TransactionInput::amount)
                .thenComparing(input -> TransactionDeduplication.normalizeMerchant(input.merchant())));
        var suggestions = categories.suggest(userId, valid.stream().filter(input -> TransactionInput.optional(input.category()) == null)
                .map(TransactionInput::categorySignal).toList()).iterator();
        int imported = 0;
        for (TransactionInput input : valid) {
            var suggestion = TransactionInput.optional(input.category()) == null ? suggestions.next() : CategoryService.Suggestion.UNAVAILABLE;
            TransactionInput resolved = suggestion.automaticCategory() == null
                    ? input : input.withCategory(suggestion.automaticCategory());
            if (transactions.insert(userId, resolved, Source.CSV, null, suggestion.modelCategory()).isPresent()) {
                imported++;
            }
        }
        return new ImportResult(imported, valid.size() - imported, review.invalidRows(), review.errors());
    }

    ReviewResult review(MultipartFile file, Mapping mapping) {
        var valid = new ArrayList<TransactionInput>();
        var errors = new ArrayList<RowError>();
        int invalidRows = 0;
        try (var reader = open(file); var parser = FORMAT.parse(reader)) {
            validateMapping(headers(parser), mapping);
            int rows = 0;
            for (CSVRecord row : parser) {
                if (++rows > MAX_ROWS) {
                    throw badRequest("A CSV can contain at most " + MAX_ROWS + " data records");
                }
                try {
                    valid.add(read(row, mapping));
                } catch (IllegalArgumentException exception) {
                    invalidRows++;
                    if (errors.size() < MAX_ERRORS) {
                        errors.add(new RowError(row.getRecordNumber(), exception.getMessage()));
                    }
                }
            }
        } catch (IOException | UncheckedIOException | IllegalArgumentException exception) {
            throw invalidCsv();
        }
        if (valid.isEmpty() && invalidRows == 0) {
            throw badRequest("The CSV has no data records");
        }
        return new ReviewResult(valid, invalidRows, errors);
    }

    private TransactionInput read(CSVRecord row, Mapping mapping) {
        if (!row.isConsistent()) {
            throw new IllegalArgumentException("Column count does not match the CSV header");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(value(row, mapping.date()), mapping.dateFormat().formatter);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("Date does not match the selected format");
        }
        Payment payment = readPayment(row, mapping);
        TransactionInput input = new TransactionInput(date, value(row, mapping.merchant()), payment.amount(), payment.direction(),
                value(row, mapping.category()), value(row, mapping.note()), value(row, mapping.paymentMode()), null);
        var violations = validator.validate(input);
        if (!violations.isEmpty()) {
            String error = violations.stream().map(item -> item.getPropertyPath() + " " + item.getMessage())
                    .sorted().findFirst().orElseThrow();
            throw new IllegalArgumentException(error);
        }
        input.validateForStorage();
        return input;
    }

    private static Payment readPayment(CSVRecord row, Mapping mapping) {
        if (mapping.amount() != null) {
            BigDecimal amount = amount(value(row, mapping.amount()));
            Direction direction = mapping.direction() == null
                    ? mapping.amountMode().direction(amount)
                    : parseDirection(value(row, mapping.direction()));
            return new Payment(amount.abs(), direction);
        }
        BigDecimal debit = columnAmount(row, mapping.debit());
        BigDecimal credit = columnAmount(row, mapping.credit());
        if ((debit.signum() == 0) == (credit.signum() == 0)) {
            throw new IllegalArgumentException("Exactly one of the debit and credit amounts must be nonzero");
        }
        return debit.signum() != 0 ? new Payment(debit.abs(), Direction.EXPENSE) : new Payment(credit.abs(), Direction.INCOME);
    }

    private static BigDecimal columnAmount(CSVRecord row, String column) {
        String text = value(row, column);
        return text.isEmpty() ? BigDecimal.ZERO : amount(text);
    }

    private static BigDecimal amount(String text) {
        String cleaned = text.replaceFirst("^(?i:INR|₹)\\s*", "").strip();
        if (cleaned.startsWith("(") && cleaned.endsWith(")")) {
            cleaned = "-" + cleaned.substring(1, cleaned.length() - 1).strip();
        }
        if (cleaned.length() > 40 || !MONEY.matcher(cleaned).matches()) {
            throw new IllegalArgumentException("Amount must be a number in INR");
        }
        try {
            return new BigDecimal(cleaned.replace(",", "")).setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Amount must have at most two decimal places");
        }
    }

    private static Direction parseDirection(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "INCOME", "CREDIT", "CR" -> Direction.INCOME;
            case "EXPENSE", "DEBIT", "DR" -> Direction.EXPENSE;
            default -> throw new IllegalArgumentException("Direction must be income/credit/CR or expense/debit/DR");
        };
    }

    private static String value(CSVRecord row, String column) {
        return column == null ? null : row.get(column).strip();
    }

    private static void validateMapping(List<String> headers, Mapping mapping) {
        String[] columns = { mapping.date(), mapping.merchant(), mapping.amount(), mapping.debit(), mapping.credit(), mapping.direction(),
                mapping.category(), mapping.note(), mapping.paymentMode() };
        for (String column : columns) {
            if (column != null && !headers.contains(column)) {
                throw badRequest("Every mapped column must exist in the CSV header");
            }
        }
        if (mapping.amount() == null) {
            if (mapping.debit() == null || mapping.credit() == null || mapping.debit().equals(mapping.credit())
                    || mapping.direction() != null || mapping.amountMode() != null) {
                throw badRequest("Map separate debit and credit columns or a single amount column");
            }
        } else if (mapping.debit() != null || mapping.credit() != null) {
            throw badRequest("Use either one amount column or separate debit and credit columns");
        } else if (mapping.direction() == null && mapping.amountMode() == null) {
            throw badRequest("Select direction or an amount interpretation");
        }
    }

    private static List<String> headers(CSVParser parser) {
        List<String> headers = parser.getHeaderNames();
        if (headers.isEmpty() || headers.size() > 100 || headers.stream().anyMatch(String::isBlank)) {
            throw badRequest("Provide a CSV header with 1–100 named columns");
        }
        return headers;
    }

    private static BufferedReader open(MultipartFile file) throws IOException {
        if (file.getSize() > 2L * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Choose a CSV file of 2 MB or less.");
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                file.getInputStream(), StandardCharsets.UTF_8.newDecoder()));
        try {
            reader.mark(1);
            if (reader.read() != '\uFEFF') {
                reader.reset();
            }
            return reader;
        } catch (IOException exception) {
            reader.close();
            throw exception;
        }
    }

    private static ResponseStatusException invalidCsv() {
        return badRequest("Read a UTF-8 comma-separated CSV with unique column names");
    }

    private static ResponseStatusException badRequest(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    record Mapping(@NotBlank String date, @NotBlank String merchant, String amount, String debit, String credit, String direction,
                   String category, String note, String paymentMode, @NotNull CsvDateFormat dateFormat,
                   AmountMode amountMode) {}

    private record Payment(BigDecimal amount, Direction direction) {}

    record Preview(List<String> headers) {}

    record ImportResult(int imported, int duplicates, int invalidRows, List<RowError> errors) {}

    record ReviewResult(List<TransactionInput> items, int invalidRows, List<RowError> errors) {}

    record RowError(long record, String message) {}

    enum CsvDateFormat {
        ISO("uuuu-MM-dd"), DAY_SLASH("dd/MM/uuuu"), DAY_DASH("dd-MM-uuuu"), MONTH_SLASH("MM/dd/uuuu");

        final DateTimeFormatter formatter;

        CsvDateFormat(String pattern) {
            formatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
        }
    }

    enum AmountMode {
        ALL_EXPENSES, ALL_INCOME, NEGATIVE_IS_EXPENSE, POSITIVE_IS_EXPENSE;

        Direction direction(BigDecimal amount) {
            boolean expense = switch (this) {
                case ALL_EXPENSES -> true;
                case ALL_INCOME -> false;
                case NEGATIVE_IS_EXPENSE -> amount.signum() < 0;
                case POSITIVE_IS_EXPENSE -> amount.signum() > 0;
            };
            return expense ? Direction.EXPENSE : Direction.INCOME;
        }
    }
}
