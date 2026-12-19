package com.spendpulse.capture;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Map;

@Component
class CaptureClient {
    private static final int FRAME_LIMIT = 1024 * 1024;
    private static final int DOCUMENT_LIMIT = 8 * 1024 * 1024;
    private final RestClient client;

    CaptureClient(RestClient.Builder builder, MlService ml) {
        client = ml.client(builder, Duration.ofSeconds(3), Duration.ofSeconds(120));
    }

    JsonNode detect(MultipartFile file, boolean preview) {
        return upload("/detect-bill", file, FRAME_LIMIT, preview);
    }

    JsonNode scan(MultipartFile file) {
        return upload("/scan-bill", file, DOCUMENT_LIMIT, null);
    }

    JsonNode statement(MultipartFile file) {
        return upload("/parse-statement", file, DOCUMENT_LIMIT, null);
    }

    JsonNode upi(String text) {
        return exchange(client.post().uri("/parse-upi").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("text", text)));
    }

    private JsonNode upload(String path, MultipartFile file, int limit, Boolean preview) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a nonempty file");
        }
        if (file.getSize() > limit) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "The uploaded file exceeds the capture limit");
        }
        var parts = new LinkedMultiValueMap<String, Object>();
        var fileHeaders = new HttpHeaders();
        fileHeaders.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        fileHeaders.setContentDisposition(ContentDisposition.formData().name("file").filename("capture").build());
        parts.add("file", new HttpEntity<>(file.getResource(), fileHeaders));
        if (preview != null) {
            parts.add("preview", preview.toString());
        }
        return exchange(client.post().uri(path).contentType(MediaType.MULTIPART_FORM_DATA).body(parts));
    }

    private JsonNode exchange(RestClient.RequestBodySpec request) {
        try {
            JsonNode result = request.retrieve().body(JsonNode.class);
            if (result == null || !result.isObject()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The capture service returned an invalid response");
            }
            return result;
        } catch (ResourceAccessException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The capture service is unavailable");
        } catch (RestClientResponseException exception) {
            int code = exception.getStatusCode().value();
            if (code == 413 || code == 422 || code == 503) {
                throw new ResponseStatusException(exception.getStatusCode(), captureError(exception));
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The capture service could not process the request");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The capture service returned an invalid response");
        }
    }

    private static String captureError(RestClientResponseException exception) {
        try {
            JsonNode response = exception.getResponseBodyAs(JsonNode.class);
            if (response != null && response.path("detail").isTextual()) {
                return response.path("detail").asText();
            }
        } catch (RestClientException ignored) {
            // A hosting proxy can return plain text or HTML while the service wakes.
        }
        return exception.getStatusCode().value() == 503
                ? "The capture service is starting up or busy. Try again shortly."
                : "Unable to process this capture";
    }
}
