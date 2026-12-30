package io.github.juliocanizalez.dunning.webhook;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONTENT_TOO_LARGE;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

import java.io.IOException;
import java.io.InputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
class WebhookController {

  private static final Logger log = LoggerFactory.getLogger(WebhookController.class);
  private static final int MAX_BODY_BYTES = 16 * 1024;

  private final SignatureVerifier verifier;
  private final WebhookIngestion ingestion;
  private final ObjectMapper json;

  WebhookController(SignatureVerifier verifier, WebhookIngestion ingestion, ObjectMapper json) {
    this.verifier = verifier;
    this.ingestion = ingestion;
    this.json = json;
  }

  @PostMapping("/webhooks/payments")
  Receipt receive(
      @RequestHeader(name = "X-Signature", defaultValue = "") String signature, InputStream body)
      throws IOException {
    var payload = body.readNBytes(MAX_BODY_BYTES + 1);
    if (payload.length > MAX_BODY_BYTES) {
      throw new ResponseStatusException(CONTENT_TOO_LARGE, "body too large");
    }
    if (!verifier.isValid(signature, payload)) {
      log.warn("rejected a webhook with an invalid or stale signature");
      throw new ResponseStatusException(UNAUTHORIZED, "invalid signature");
    }
    return new Receipt(ingestion.ingest(parse(payload)));
  }

  private PaymentEvent parse(byte[] payload) {
    try {
      var event = json.readValue(payload, PaymentEvent.class);
      if (event != null) {
        return event;
      }
    } catch (JacksonException e) {
      log.warn("rejected a signed webhook with an invalid payload: {}", e.getOriginalMessage());
    }
    throw new ResponseStatusException(BAD_REQUEST, "invalid payment event");
  }

  record Receipt(WebhookIngestion.Outcome outcome) {}
}
