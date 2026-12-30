package io.github.juliocanizalez.dunning.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

public record RetrySchedule(List<Duration> delays) {

  public RetrySchedule {
    delays = List.copyOf(delays);
    if (delays.isEmpty() || delays.stream().anyMatch(d -> d.isNegative() || d.isZero())) {
      throw new IllegalArgumentException(
          "retry delays must be a non-empty list of positive values");
    }
  }

  public CaseState open(Instant now) {
    return new CaseState.Retrying(0, now.plus(delays.getFirst()));
  }

  CaseState afterDecline(int attempts, Instant now) {
    return attempts < delays.size()
        ? new CaseState.Retrying(attempts, now.plus(delays.get(attempts)))
        : new CaseState.Suspended(attempts);
  }
}
