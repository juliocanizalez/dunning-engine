package io.github.juliocanizalez.dunning.charging;

import io.github.juliocanizalez.dunning.cases.CaseRepository;
import io.github.juliocanizalez.dunning.cases.CaseService;
import io.github.juliocanizalez.dunning.cases.DunningCase;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ChargeScheduler {

  private static final Logger log = LoggerFactory.getLogger(ChargeScheduler.class);
  private static final Duration LEASE = Duration.ofMinutes(5);

  private final CaseRepository repository;
  private final CaseService service;
  private final PaymentGateway gateway;
  private final Clock clock;

  ChargeScheduler(
      CaseRepository repository, CaseService service, PaymentGateway gateway, Clock clock) {
    this.repository = repository;
    this.service = service;
    this.gateway = gateway;
    this.clock = clock;
  }

  @Scheduled(
      fixedDelayString = "${dunning.poll-interval}",
      initialDelayString = "${dunning.poll-interval}")
  public void chargeDueCases() {
    for (var claimed = claim(); claimed.isPresent(); claimed = claim()) {
      charge(claimed.get());
    }
  }

  private Optional<DunningCase> claim() {
    var now = clock.instant();
    return repository.claimDue(now, now.plus(LEASE));
  }

  private void charge(DunningCase dunningCase) {
    int attempt = dunningCase.state().attempts() + 1;
    try {
      var result = gateway.charge(dunningCase.id() + ":" + attempt, dunningCase);
      service.settle(dunningCase.id(), attempt, result);
    } catch (RuntimeException e) {
      log.warn(
          "charge outcome unknown for case {} attempt {}, retrying after the lease expires",
          dunningCase.id(),
          attempt,
          e);
    }
  }
}
