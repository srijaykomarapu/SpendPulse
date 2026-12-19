package com.spendpulse.transaction;

import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/transactions/csv")
class CsvStatementController {
    private final CsvStatementService statements;

    CsvStatementController(CsvStatementService statements) {
        this.statements = statements;
    }

    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CsvStatementService.Preview preview(@RequestPart("file") MultipartFile file) {
        return statements.preview(file);
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CsvStatementService.ImportResult importStatement(@AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") MultipartFile file, @RequestPart("mapping") @Valid CsvStatementService.Mapping mapping) {
        return statements.importStatement(TransactionController.userId(jwt), file, mapping);
    }

    @PostMapping(value = "/review", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CsvStatementService.ReviewResult review(@RequestPart("file") MultipartFile file,
            @RequestPart("mapping") @Valid CsvStatementService.Mapping mapping) {
        return statements.review(file, mapping);
    }
}
