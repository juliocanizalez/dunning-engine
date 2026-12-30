package io.github.juliocanizalez.dunning.domain;

import static io.github.juliocanizalez.dunning.domain.Trigger.CANCEL;
import static io.github.juliocanizalez.dunning.domain.Trigger.CHARGE_APPROVED;
import static io.github.juliocanizalez.dunning.domain.Trigger.CHARGE_DECLINED;
import static io.github.juliocanizalez.dunning.domain.Trigger.FORCE_RETRY;
import static io.github.juliocanizalez.dunning.domain.Trigger.PAYMENT_SUCCEEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.juliocanizalez.dunning.domain.CaseState.Cancelled;
import io.github.juliocanizalez.dunning.domain.CaseState.Recovered;
import io.github.juliocanizalez.dunning.domain.CaseState.Retrying;
import io.github.juliocanizalez.dunning.domain.CaseState.Suspended;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class StateMachineTest {

  private static final Instant NOW = Instant.parse("2027-03-01T12:00:00Z");
  private static final Instant LATER = NOW.plus(Duration.ofDays(1));
  private static final RetrySchedule SCHEDULE =
      new RetrySchedule(
          List.of(Duration.ofDays(1), Duration.ofDays(2), Duration.ofDays(2), Duration.ofDays(2)));

  private static Stream<Arguments> transitions() {
    var retrying = new Retrying(1, LATER);
    var suspended = new Suspended(4);
    var recovered = new Recovered(2);
    var cancelled = new Cancelled(1);
    return Stream.of(
        Arguments.of(retrying, PAYMENT_SUCCEEDED, new Recovered(1)),
        Arguments.of(retrying, CHARGE_APPROVED, new Recovered(2)),
        Arguments.of(retrying, CHARGE_DECLINED, new Retrying(2, NOW.plus(Duration.ofDays(2)))),
        Arguments.of(retrying, CANCEL, new Cancelled(1)),
        Arguments.of(retrying, FORCE_RETRY, new Retrying(1, NOW)),
        Arguments.of(suspended, PAYMENT_SUCCEEDED, new Recovered(4)),
        Arguments.of(suspended, CHARGE_APPROVED, new Recovered(5)),
        Arguments.of(suspended, CHARGE_DECLINED, null),
        Arguments.of(suspended, CANCEL, new Cancelled(4)),
        Arguments.of(suspended, FORCE_RETRY, new Retrying(4, NOW)),
        Arguments.of(recovered, PAYMENT_SUCCEEDED, null),
        Arguments.of(recovered, CHARGE_APPROVED, null),
        Arguments.of(recovered, CHARGE_DECLINED, null),
        Arguments.of(recovered, CANCEL, null),
        Arguments.of(recovered, FORCE_RETRY, null),
        Arguments.of(cancelled, PAYMENT_SUCCEEDED, new Recovered(1)),
        Arguments.of(cancelled, CHARGE_APPROVED, new Recovered(2)),
        Arguments.of(cancelled, CHARGE_DECLINED, null),
        Arguments.of(cancelled, CANCEL, null),
        Arguments.of(cancelled, FORCE_RETRY, null));
  }

  @ParameterizedTest(name = "{0} on {1} gives {2}")
  @MethodSource("transitions")
  void applies_or_rejects_every_transition(CaseState from, Trigger trigger, CaseState expected) {
    assertThat(from.on(trigger, NOW, SCHEDULE)).isEqualTo(Optional.ofNullable(expected));
  }

  @Test
  void covers_every_state_and_trigger_pair() {
    var covered =
        transitions()
            .map(a -> ((CaseState) a.get()[0]).name() + " " + a.get()[1])
            .collect(Collectors.toSet());

    assertThat(covered).hasSize(CaseState.Name.values().length * Trigger.values().length);
  }

  @Test
  void retries_on_days_1_3_5_and_7_then_suspends() {
    CaseState state = SCHEDULE.open(NOW);
    var days = Stream.<Long>builder();

    while (state instanceof Retrying retrying) {
      days.add(Duration.between(NOW, retrying.nextAttemptAt()).toDays());
      state = state.on(CHARGE_DECLINED, retrying.nextAttemptAt(), SCHEDULE).orElseThrow();
    }

    assertThat(days.build()).containsExactly(1L, 3L, 5L, 7L);
    assertThat(state).isEqualTo(new Suspended(4));
  }

  @Test
  void rejects_a_schedule_that_is_empty_or_not_positive() {
    assertThatThrownBy(() -> new RetrySchedule(List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RetrySchedule(List.of(Duration.ZERO)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RetrySchedule(List.of(Duration.ofDays(-1))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void suspends_again_when_a_forced_retry_on_a_suspended_case_is_declined() {
    var forced = new Suspended(4).on(FORCE_RETRY, NOW, SCHEDULE).orElseThrow();

    assertThat(forced.on(CHARGE_DECLINED, NOW, SCHEDULE)).contains(new Suspended(5));
  }
}
