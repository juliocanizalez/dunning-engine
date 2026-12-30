package io.github.juliocanizalez.dunning.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.juliocanizalez.dunning.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookTest extends IntegrationTest {

  private static final String WRONG_SECRET = "another-secret-that-is-also-long-enough";

  @Test
  void opens_a_case_due_in_one_day_on_a_signed_failure() throws Exception {
    deliver(failed("evt_1", "inv_1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.outcome").value("OPENED"));

    var nextAttempt =
        jdbc.sql("select next_attempt_at from dunning_case where invoice_id = 'inv_1'")
            .query(java.time.OffsetDateTime.class)
            .single();
    assertThat(nextAttempt.toInstant()).isEqualTo(START.plus(Duration.ofDays(1)));
  }

  @Test
  void rejects_a_delivery_without_a_signature() throws Exception {
    deliver(failed("evt_1", "inv_1"), null).andExpect(status().isUnauthorized());

    assertNothingStored();
  }

  @Test
  void rejects_a_signature_made_with_another_secret() throws Exception {
    var body = failed("evt_1", "inv_1");

    deliver(body, sign(WRONG_SECRET, clock.instant(), body)).andExpect(status().isUnauthorized());

    assertNothingStored();
  }

  @Test
  void rejects_a_body_changed_after_signing() throws Exception {
    var body = failed("evt_1", "inv_1");
    var signature = sign(SECRET, clock.instant(), body);

    deliver(body.replace("4900", "1"), signature).andExpect(status().isUnauthorized());

    assertNothingStored();
  }

  @ParameterizedTest
  @ValueSource(longs = {-301, 301})
  void rejects_a_timestamp_outside_the_tolerance(long skewSeconds) throws Exception {
    var body = failed("evt_1", "inv_1");

    deliver(body, sign(SECRET, clock.instant().plusSeconds(skewSeconds), body))
        .andExpect(status().isUnauthorized());

    assertNothingStored();
  }

  @ParameterizedTest
  @ValueSource(longs = {-300, 300})
  void accepts_a_timestamp_at_the_edge_of_the_tolerance(long skewSeconds) throws Exception {
    var body = failed("evt_1", "inv_1");

    deliver(body, sign(SECRET, clock.instant().plusSeconds(skewSeconds), body))
        .andExpect(status().isOk());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "v1=abc",
        "t=now,v1=00",
        "t=1,v1=zz",
        "t=99999999999999999999,v1=0000000000000000000000000000000000000000000000000000000000000000"
      })
  void rejects_a_malformed_signature_header(String header) throws Exception {
    deliver(failed("evt_1", "inv_1"), header).andExpect(status().isUnauthorized());
  }

  @Test
  void rejects_a_captured_delivery_replayed_after_the_tolerance() throws Exception {
    var body = failed("evt_1", "inv_1");
    var signature = sign(SECRET, clock.instant(), body);
    deliver(body, signature).andExpect(status().isOk());

    clock.advance(Duration.ofMinutes(6));

    deliver(body, signature).andExpect(status().isUnauthorized());
  }

  @Test
  void applies_a_replayed_event_id_only_once() throws Exception {
    var body = failed("evt_1", "inv_1");
    deliver(body).andExpect(jsonPath("$.outcome").value("OPENED"));

    deliver(body).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DUPLICATE"));

    assertThat(count("dunning_case")).isEqualTo(1);
    assertThat(count("case_transition")).isEqualTo(1);
  }

  @Test
  void processes_the_redelivery_of_an_event_whose_first_handling_failed() throws Exception {
    var body = failed("evt_1", "inv_1");
    jdbc.sql("alter table case_transition add constraint outage check (false) not valid").update();
    try {
      assertThatThrownBy(() -> deliver(body)).hasRootCauseInstanceOf(java.sql.SQLException.class);
    } finally {
      jdbc.sql("alter table case_transition drop constraint outage").update();
    }
    assertNothingStored();

    deliver(body).andExpect(jsonPath("$.outcome").value("OPENED"));
  }

  @Test
  void ignores_a_second_failure_for_an_invoice_that_has_a_case() throws Exception {
    openCase("inv_1");

    deliver(failed("evt_2", "inv_1")).andExpect(jsonPath("$.outcome").value("IGNORED"));

    assertThat(count("case_transition")).isEqualTo(1);
  }

  @Test
  void recovers_a_retrying_case_when_the_payment_succeeds() throws Exception {
    var id = openCase("inv_1");

    deliver(succeeded("evt_2", "inv_1")).andExpect(jsonPath("$.outcome").value("RECOVERED"));

    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "CANCELLED"})
  void recovers_a_closed_case_when_the_payment_succeeds(String state) throws Exception {
    var id = openCase("inv_1");
    jdbc.sql("update dunning_case set state = :state, next_attempt_at = null")
        .param("state", state)
        .update();

    deliver(succeeded("evt_2", "inv_1")).andExpect(jsonPath("$.outcome").value("RECOVERED"));

    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @Test
  void ignores_a_success_for_an_already_recovered_case() throws Exception {
    openCase("inv_1");
    deliver(succeeded("evt_2", "inv_1"));

    deliver(succeeded("evt_3", "inv_1")).andExpect(jsonPath("$.outcome").value("IGNORED"));

    assertThat(count("case_transition")).isEqualTo(2);
  }

  @Test
  void does_not_open_a_case_when_the_failure_arrives_after_the_success() throws Exception {
    deliver(succeeded("evt_2", "inv_1")).andExpect(jsonPath("$.outcome").value("IGNORED"));

    deliver(failed("evt_1", "inv_1")).andExpect(jsonPath("$.outcome").value("IGNORED"));

    assertThat(count("dunning_case")).isZero();
  }

  @Test
  void never_leaves_a_case_retrying_when_failure_and_success_race() throws Exception {
    try (var pool = Executors.newFixedThreadPool(8)) {
      List<Callable<Object>> deliveries =
          IntStream.range(0, 40)
              .boxed()
              .<Callable<Object>>mapMulti((i, sink) -> {
                sink.accept(() -> deliver(failed("f_" + i, "inv_" + i)));
                sink.accept(() -> deliver(succeeded("s_" + i, "inv_" + i)));
              })
              .toList();

      for (var delivery : pool.invokeAll(deliveries)) {
        delivery.get();
      }
    }

    assertThat(count("webhook_event")).isEqualTo(80);
    assertThat(
            jdbc.sql("select count(*) from dunning_case where state <> 'RECOVERED'")
                .query(Integer.class)
                .single())
        .isZero();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "not json",
        "null",
        "{}",
        "{\"id\":\"e\",\"type\":\"payment.refunded\",\"invoiceId\":\"i\"}",
        "{\"id\":\"e\",\"type\":\"payment.succeeded\"}",
        "{\"id\":\"e e\",\"type\":\"payment.succeeded\",\"invoiceId\":\"i\"}",
        "{\"id\":\"e\",\"type\":\"payment.failed\",\"invoiceId\":\"i\",\"subscriptionId\":\"s\",\"amountMinor\":0,\"currency\":\"USD\"}",
        "{\"id\":\"e\",\"type\":\"payment.failed\",\"invoiceId\":\"i\",\"subscriptionId\":\"s\",\"amountMinor\":49.9,\"currency\":\"USD\"}",
        "{\"id\":\"e\",\"type\":\"payment.failed\",\"invoiceId\":\"i\",\"subscriptionId\":\"s\",\"currency\":\"USD\"}",
        "{\"id\":\"e\",\"type\":\"payment.failed\",\"invoiceId\":\"i\",\"subscriptionId\":\"s\",\"amountMinor\":5,\"currency\":\"usd\"}"
      })
  void rejects_an_invalid_payload_with_400(String body) throws Exception {
    deliver(body).andExpect(status().isBadRequest());

    assertNothingStored();
  }

  @Test
  void rejects_an_oversized_body_with_413() throws Exception {
    deliver(failed("evt_1", "inv_1") + " ".repeat(20_000)).andExpect(status().isContentTooLarge());

    assertNothingStored();
  }

  @Test
  void refuses_a_secret_shorter_than_32_bytes() {
    assertThatThrownBy(() -> new SignatureVerifier("too-short", clock))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private void assertNothingStored() {
    assertThat(count("webhook_event")).isZero();
    assertThat(count("dunning_case")).isZero();
  }

  private int count(String table) {
    return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
  }
}
