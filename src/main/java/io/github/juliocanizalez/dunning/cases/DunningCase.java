package io.github.juliocanizalez.dunning.cases;

import io.github.juliocanizalez.dunning.domain.CaseState;
import java.time.Instant;
import java.util.UUID;

public record DunningCase(
    UUID id,
    String invoiceId,
    String subscriptionId,
    long amountMinor,
    String currency,
    CaseState state,
    Instant openedAt,
    Instant updatedAt) {

  DunningCase moveTo(CaseState next, Instant now) {
    return new DunningCase(
        id, invoiceId, subscriptionId, amountMinor, currency, next, openedAt, now);
  }
}
