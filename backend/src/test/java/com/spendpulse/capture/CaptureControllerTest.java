package com.spendpulse.capture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.spendpulse.category.CategoryService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CaptureControllerTest {
    @Test
    void returnsReviewDraftWhenOcrCannotReadTheMerchant() throws Exception {
        var capture = mock(CaptureClient.class);
        var categories = mock(CategoryService.class);
        var controller = new CaptureController(capture, categories, mock(MlService.class));
        var file = new MockMultipartFile("file", "receipt.jpg", "image/jpeg", new byte[]{1});
        var jwt = Jwt.withTokenValue("test").header("alg", "none").subject(UUID.randomUUID().toString()).build();
        var draft = new ObjectMapper().readTree("""
                {
                  "merchant": null,
                  "normalized_merchant": null,
                  "draft": {"merchant": {"value": null}, "amount": {"value": "145.00"}},
                  "engine": "Tesseract"
                }
                """);
        when(capture.scan(file)).thenReturn(draft);

        assertEquals(draft, controller.scan(jwt, file));
    }
}
