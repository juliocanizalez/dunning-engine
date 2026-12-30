package io.github.juliocanizalez.dunning.cases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.juliocanizalez.dunning.IntegrationTest;
import io.github.juliocanizalez.dunning.charging.ChargeScheduler;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

class CaseApiTest extends IntegrationTest {

  @Autowired ChargeScheduler scheduler;

  @Test
  void rejects_a_request_without_a_token_with_401() throws Exception {
    var id = openCase("inv_1");

    mvc.perform(get("/cases?state=RETRYING")).andExpect(status().isUnauthorized());
    mvc.perform(get("/cases/" + id)).andExpect(status().isUnauthorized());
    mvc.perform(post("/cases/" + id + "/cancel")).andExpect(status().isUnauthorized());
    mvc.perform(post("/cases/" + id + "/retry")).andExpect(status().isUnauthorized());
    assertThat(stateOf(id)).isEqualTo("RETRYING");
  }

  @Test
  void rejects_an_expired_token_with_401() throws Exception {
    assertRejected(token(c -> c.expirationTime(Date.from(Instant.now().minusSeconds(600)))));
  }

  @Test
  void rejects_a_token_without_an_expiry_with_401() throws Exception {
    assertRejected(token(c -> c.expirationTime(null)));
  }

  @Test
  void rejects_a_token_for_another_audience_with_401() throws Exception {
    assertRejected(token(c -> c.audience("another-service")));
  }

  @Test
  void rejects_a_token_without_a_subject_with_401() throws Exception {
    assertRejected(token(c -> c.subject(null)));
  }

  @Test
  void rejects_a_token_signed_by_another_key_with_401() throws Exception {
    assertRejected(token(c -> c, rsaKeys()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "billing:read", "billing:write"})
  void denies_mutations_without_the_admin_scope_with_403(String scope) throws Exception {
    var id = openCase("inv_1");

    mvc.perform(as(scope, post("/cases/" + id + "/cancel"))).andExpect(status().isForbidden());
    mvc.perform(as(scope, post("/cases/" + id + "/retry"))).andExpect(status().isForbidden());

    assertThat(stateOf(id)).isEqualTo("RETRYING");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "billing:admin"})
  void denies_reads_without_the_read_scope_with_403(String scope) throws Exception {
    var id = openCase("inv_1");

    mvc.perform(as(scope, get("/cases?state=RETRYING"))).andExpect(status().isForbidden());
    mvc.perform(as(scope, get("/cases/" + id))).andExpect(status().isForbidden());
  }

  @Test
  void denies_routes_that_are_not_declared() throws Exception {
    mvc.perform(as("billing:read billing:admin", get("/anything")))
        .andExpect(status().isForbidden());
  }

  @Test
  void lists_cases_of_one_state_newest_first_in_pages() throws Exception {
    openCase("inv_old");
    clock.advance(Duration.ofMinutes(1));
    openCase("inv_mid");
    clock.advance(Duration.ofMinutes(1));
    openCase("inv_new");
    deliver(succeeded("evt_s", "inv_mid"));

    mvc.perform(as("billing:read", get("/cases?state=RETRYING&size=1")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(2))
        .andExpect(jsonPath("$.items.length()").value(1))
        .andExpect(jsonPath("$.items[0].invoiceId").value("inv_new"));
    mvc.perform(as("billing:read", get("/cases?state=RETRYING&size=1&page=1")))
        .andExpect(jsonPath("$.items[0].invoiceId").value("inv_old"));
    mvc.perform(as("billing:read", get("/cases?state=RETRYING&size=1&page=2")))
        .andExpect(jsonPath("$.items.length()").value(0));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "?state=LOST",
        "?state=RETRYING&size=0",
        "?state=RETRYING&size=101",
        "?state=RETRYING&page=-1",
        "?state=RETRYING&page=x"
      })
  void rejects_invalid_list_parameters_with_400(String query) throws Exception {
    mvc.perform(as("billing:read", get("/cases" + query))).andExpect(status().isBadRequest());
  }

  @Test
  void returns_404_for_an_unknown_case() throws Exception {
    var id = UUID.randomUUID();

    mvc.perform(as("billing:read", get("/cases/" + id))).andExpect(status().isNotFound());
    mvc.perform(as("billing:admin", post("/cases/" + id + "/cancel")))
        .andExpect(status().isNotFound());
  }

  @Test
  void records_who_cancelled_a_case() throws Exception {
    var id = openCase("inv_1");

    mvc.perform(as("billing:admin", post("/cases/" + id + "/cancel")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.state").value("CANCELLED"))
        .andExpect(jsonPath("$.nextAttemptAt").isEmpty());

    mvc.perform(as("billing:read", get("/cases/" + id)))
        .andExpect(jsonPath("$.history[0].cause").value("PAYMENT_FAILED"))
        .andExpect(jsonPath("$.history[1].from").value("RETRYING"))
        .andExpect(jsonPath("$.history[1].to").value("CANCELLED"))
        .andExpect(jsonPath("$.history[1].actor").value("ops@example.test"));
  }

  @Test
  void rejects_an_illegal_command_with_409_and_records_nothing() throws Exception {
    var id = openCase("inv_1");
    mvc.perform(as("billing:admin", post("/cases/" + id + "/cancel")));

    mvc.perform(as("billing:admin", post("/cases/" + id + "/cancel")))
        .andExpect(status().isConflict());
    mvc.perform(as("billing:admin", post("/cases/" + id + "/retry")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("FORCE_RETRY is not allowed in state CANCELLED"));

    assertThat(jdbc.sql("select count(*) from case_transition").query(Integer.class).single())
        .isEqualTo(2);
  }

  @Test
  void charges_on_the_next_run_after_a_forced_retry() throws Exception {
    var id = openCase("inv_1");

    mvc.perform(as("billing:admin", post("/cases/" + id + "/retry")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nextAttemptAt").value(START.toString()));
    scheduler.chargeDueCases();

    assertThat(gateway.keys()).containsExactly(id + ":1");
    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "update case_transition set actor = 'someone else'",
        "delete from case_transition",
        "truncate case_transition"
      })
  void keeps_the_history_append_only(String statement) throws Exception {
    openCase("inv_1");

    assertThatThrownBy(() -> jdbc.sql(statement).update()).hasMessageContaining("append-only");
  }

  private void assertRejected(String token) throws Exception {
    mvc.perform(get("/cases?state=RETRYING").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
  }
}
