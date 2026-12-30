package io.github.juliocanizalez.dunning.webhook;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.regex.Pattern;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
  @JsonSubTypes.Type(value = PaymentEvent.Failed.class, name = PaymentEvent.FAILED),
  @JsonSubTypes.Type(value = PaymentEvent.Succeeded.class, name = PaymentEvent.SUCCEEDED)
})
sealed interface PaymentEvent {

  String FAILED = "payment.failed";
  String SUCCEEDED = "payment.succeeded";
  Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
  Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

  String id();

  String invoiceId();

  default String type() {
    return switch (this) {
      case Failed _ -> FAILED;
      case Succeeded _ -> SUCCEEDED;
    };
  }

  record Failed(
      String id, String invoiceId, String subscriptionId, long amountMinor, String currency)
      implements PaymentEvent {

    public Failed {
      require("id", id, IDENTIFIER);
      require("invoiceId", invoiceId, IDENTIFIER);
      require("subscriptionId", subscriptionId, IDENTIFIER);
      require("currency", currency, CURRENCY);
      if (amountMinor <= 0) {
        throw new IllegalArgumentException("amountMinor must be positive");
      }
    }
  }

  record Succeeded(String id, String invoiceId) implements PaymentEvent {

    public Succeeded {
      require("id", id, IDENTIFIER);
      require("invoiceId", invoiceId, IDENTIFIER);
    }
  }

  private static void require(String field, String value, Pattern pattern) {
    if (value == null || !pattern.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " is missing or malformed");
    }
  }
}
