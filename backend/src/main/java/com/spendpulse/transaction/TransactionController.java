package com.spendpulse.transaction;

import com.spendpulse.category.CategoryService;
import com.spendpulse.category.CategoryService.Signal;
import com.spendpulse.category.CategoryService.Suggestion;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.spendpulse.transaction.TransactionRepository.*;

@RestController
@RequestMapping("/api/transactions")
class TransactionController {
    private final TransactionRepository transactions;
    private final CategoryService categories;

    TransactionController(TransactionRepository transactions, CategoryService categories) {
        this.transactions = transactions;
        this.categories = categories;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageView list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) @Size(max = 200) String search,
              @RequestParam(required = false) @Size(max = 100) String category,
              @RequestParam(required = false) Direction direction,
              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
              @RequestParam(defaultValue = "0") @Min(0) int page,
              @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Start date must be on or before the end date");
        }
        UUID owner = userId(jwt);
        Page result = transactions.list(owner, new Filters(TransactionInput.optional(search),
                TransactionInput.optional(category), direction, from, to, page, size));
        return pageView(owner, result);
    }

    @GetMapping("/{id}")
    TransactionView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID owner = userId(jwt);
        return view(owner, transactions.find(owner, id).orElseThrow(TransactionController::notFound));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    TransactionView create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TransactionInput input) {
        validateEntry(input);
        UUID owner = userId(jwt);
        Suggestion suggestion = TransactionInput.optional(input.category()) == null
                ? categories.suggest(owner, input.categorySignal()) : Suggestion.UNAVAILABLE;
        TransactionInput resolved = suggestion.automaticCategory() == null
                ? input : input.withCategory(suggestion.automaticCategory());
        return view(owner, transactions.insert(owner, resolved, Source.MANUAL, null, suggestion.modelCategory())
                .orElseThrow(TransactionController::duplicate));
    }

    @PostMapping("/review")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    TransactionView saveReview(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ReviewRequest review) {
        validateEntry(review.transaction());
        UUID owner = userId(jwt);
        Suggestion suggestion = Suggestion.UNAVAILABLE;
        if (review.suggestionReviewed()) {
            categories.lockOwner(owner);
            suggestion = categories.suggest(owner, review.transaction().categorySignal());
        }
        UUID receiptId = null;
        if (review.source() == CaptureSource.RECEIPT && review.filename() != null && review.mediaType() != null) {
            receiptId = transactions.recordReceipt(owner, review.filename(), review.mediaType());
        }
        Entry saved = transactions.insert(owner, review.transaction(), Source.valueOf(review.source().name()), receiptId,
                        suggestion.modelCategory())
                .orElseThrow(TransactionController::duplicate);
        if (suggestion.category() != null && saved.category() != null) {
            categories.correct(owner, saved.id(), signal(saved), suggestion.modelCategory(), suggestion.category(), saved.category());
        }
        categories.recordStoreAlias(owner, review.detectedMerchant(), saved.merchant());
        return view(owner, saved);
    }

    @PutMapping("/{id}")
    @Transactional
    TransactionView update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody TransactionInput input) {
        validateEntry(input);
        UUID owner = userId(jwt);
        categories.lockOwner(owner);
        Entry previous = transactions.findForUpdate(owner, id).orElseThrow(TransactionController::notFound);
        boolean sameSignal = signal(previous).equals(input.categorySignal());
        try {
            Entry edited = transactions.update(owner, id, input, sameSignal ? previous.predictedCategory() : null)
                    .orElseThrow(TransactionController::notFound);
            boolean sameMerchant = TransactionDeduplication.normalizeMerchant(previous.merchant())
                    .equals(TransactionDeduplication.normalizeMerchant(edited.merchant()));
            if (sameMerchant && !Objects.equals(previous.category(), edited.category())) {
                categories.correct(owner, id, signal(edited), edited.predictedCategory(), previous.category(), edited.category());
            }
            return view(owner, edited);
        } catch (DuplicateKeyException exception) {
            throw duplicate();
        }
    }

    @PatchMapping("/{id}/category")
    @Transactional
    TransactionView updateCategory(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                         @Valid @RequestBody CategoryUpdate update) {
        UUID owner = userId(jwt);
        categories.lockOwner(owner);
        Entry previous = transactions.findForUpdate(owner, id).orElseThrow(TransactionController::notFound);
        Entry edited = transactions.updateCategory(owner, id, update.category()).orElseThrow(TransactionController::notFound);
        if (!Objects.equals(previous.category(), edited.category())) {
            categories.correct(owner, id, signal(edited), previous.predictedCategory(), previous.category(), edited.category());
        }
        return view(owner, edited);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID owner = userId(jwt);
        categories.lockOwner(owner);
        if (!transactions.delete(owner, id)) {
            throw notFound();
        }
    }

    static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    private static void validateEntry(TransactionInput input) {
        try {
            input.validateForStorage();
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage());
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Transaction not found");
    }

    private static ResponseStatusException duplicate() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "A transaction already uses this date, amount, and merchant");
    }

    private static Signal signal(Entry entry) {
        return new Signal(entry.merchant(), entry.note(), entry.paymentMode(), entry.direction().name());
    }

    private TransactionView view(UUID owner, Entry entry) {
        var items = transactions.itemsFor(owner, List.of(entry.id())).getOrDefault(entry.id(), List.of());
        return TransactionView.from(entry, items);
    }

    private PageView pageView(UUID owner, Page page) {
        var itemsByTransaction = transactions.itemsFor(owner,
                page.items().stream().map(Entry::id).toList());
        return new PageView(page.items().stream()
                .map(entry -> TransactionView.from(entry,
                        itemsByTransaction.getOrDefault(entry.id(), List.of())))
                .toList(), page.total());
    }

    record CategoryUpdate(@Size(max = 100) @Pattern(regexp = "[^\\x00]*") String category) {}

    record ReviewRequest(@NotNull @Valid TransactionInput transaction, @NotNull CaptureSource source,
                         @Size(max = 255) @Pattern(regexp = "[^\\x00-\\x1f/\\\\]+") String filename,
                         @Pattern(regexp = "image/(?:jpeg|png|webp)|application/pdf") String mediaType,
                         boolean suggestionReviewed,
                         @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String detectedMerchant) {}

    record TransactionView(UUID id, LocalDate date, String merchant, BigDecimal amount, Direction direction,
                           String category, String note, String paymentMode, BigDecimal tax, String source,
                           String predictedCategory, List<Item> items) {
        static TransactionView from(Entry entry, List<Item> items) {
            return new TransactionView(entry.id(), entry.date(), entry.merchant(), entry.amount(), entry.direction(),
                    entry.category(), entry.note(), entry.paymentMode(), entry.tax(), entry.source(),
                    entry.predictedCategory(), items);
        }
    }

    record PageView(List<TransactionView> items, long total) {}

    enum CaptureSource { RECEIPT, PDF, CSV, UPI }
}
