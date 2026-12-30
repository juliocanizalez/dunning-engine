package io.github.juliocanizalez.dunning.domain;

import java.time.Instant;
import java.util.Optional;

public sealed interface CaseState {

  enum Name {
    RETRYING,
    SUSPENDED,
    RECOVERED,
    CANCELLED
  }

  int attempts();

  record Retrying(int attempts, Instant nextAttemptAt) implements CaseState {}

  record Suspended(int attempts) implements CaseState {}

  record Recovered(int attempts) implements CaseState {}

  record Cancelled(int attempts) implements CaseState {}

  default Name name() {
    return switch (this) {
      case Retrying _ -> Name.RETRYING;
      case Suspended _ -> Name.SUSPENDED;
      case Recovered _ -> Name.RECOVERED;
      case Cancelled _ -> Name.CANCELLED;
    };
  }

  default Optional<CaseState> on(Trigger trigger, Instant now, RetrySchedule schedule) {
    int count = attempts();
    CaseState next =
        switch (this) {
          case Retrying _ ->
              switch (trigger) {
                case PAYMENT_SUCCEEDED -> new Recovered(count);
                case CHARGE_APPROVED -> new Recovered(count + 1);
                case CHARGE_DECLINED -> schedule.afterDecline(count + 1, now);
                case CANCEL -> new Cancelled(count);
                case FORCE_RETRY -> new Retrying(count, now);
              };
          case Suspended _ ->
              switch (trigger) {
                case PAYMENT_SUCCEEDED -> new Recovered(count);
                case CHARGE_APPROVED -> new Recovered(count + 1);
                case CHARGE_DECLINED -> null;
                case CANCEL -> new Cancelled(count);
                case FORCE_RETRY -> new Retrying(count, now);
              };
          case Cancelled _ ->
              switch (trigger) {
                case PAYMENT_SUCCEEDED -> new Recovered(count);
                case CHARGE_APPROVED -> new Recovered(count + 1);
                case CHARGE_DECLINED, CANCEL, FORCE_RETRY -> null;
              };
          case Recovered _ -> null;
        };
    return Optional.ofNullable(next);
  }
}
