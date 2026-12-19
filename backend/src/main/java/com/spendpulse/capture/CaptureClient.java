package com.spendpulse.capture;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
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

    CaptureClient(RestClient.Builder builder, @Value("${spendpulse.capture.service-url}") String serviceUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(120));
        client = builder.baseUrl(serviceUrl).requestFactory(factory).build();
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
                JsonNode response = exception.getResponseBodyAs(JsonNode.class);
                JsonNode detail = response == null ? null : response.get("detail");
                String message = detail != null && detail.isTextual() ? detail.asText() : "Unable to process this capture";
                throw new ResponseStatusException(exception.getStatusCode(), message);
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The capture service could not process the request");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The capture service returned an invalid response");
        }
    }
}
