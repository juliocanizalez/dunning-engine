package io.github.juliocanizalez.dunning.webhook;

import io.github.juliocanizalez.dunning.cases.CaseService;
import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WebhookIngestion {

  private static final String ACTOR = "webhook";

  enum Outcome {
    OPENED,
    RECOVERED,
    DUPLICATE,
    IGNORED
  }

  private final JdbcClient jdbc;
  private final CaseService cases;
  private final Clock clock;

  WebhookIngestion(JdbcClient jdbc, CaseService cases, Clock clock) {
    this.jdbc = jdbc;
    this.cases = cases;
    this.clock = clock;
  }

  @Transactional
  Outcome ingest(PaymentEvent event) {
    lockInvoice(event.invoiceId());
    if (!remember(event)) {
      return Outcome.DUPLICATE;
    }
    return switch (event) {
      case PaymentEvent.Failed(
              var _,
              var invoiceId,
              var subscriptionId,
              var amountMinor,
              var currency) ->
          !alreadyPaid(invoiceId)
                  && cases.open(invoiceId, subscriptionId, amountMinor, currency, ACTOR)
              ? Outcome.OPENED
              : Outcome.IGNORED;
      case PaymentEvent.Succeeded(var _, var invoiceId) ->
          cases.recover(invoiceId, ACTOR) ? Outcome.RECOVERED : Outcome.IGNORED;
    };
  }

  private void lockInvoice(String invoiceId) {
    jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:invoiceId, 0))")
        .param("invoiceId", invoiceId)
        .query((rs, row) -> row)
        .single();
  }

  private boolean remember(PaymentEvent event) {
    return jdbc.sql(
                """
                insert into webhook_event (event_id, type, invoice_id, received_at)
                values (:id, :type, :invoiceId, :receivedAt)
                on conflict (event_id) do nothing
                """)
            .param("id", event.id())
            .param("type", event.type())
            .param("invoiceId", event.invoiceId())
            .param("receivedAt", clock.instant().atOffset(ZoneOffset.UTC))
            .update()
        == 1;
  }

  private boolean alreadyPaid(String invoiceId) {
    return jdbc.sql(
            """
            select exists (
              select 1 from webhook_event
              where invoice_id = :invoiceId and type = 'payment.succeeded')
            """)
        .param("invoiceId", invoiceId)
        .query(Boolean.class)
        .single();
  }
}
