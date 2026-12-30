package io.github.juliocanizalez.dunning.cases;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import io.github.juliocanizalez.dunning.charging.ChargeResult;
import io.github.juliocanizalez.dunning.domain.CaseState;
import io.github.juliocanizalez.dunning.domain.RetrySchedule;
import io.github.juliocanizalez.dunning.domain.Trigger;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CaseService {

  private static final Logger log = LoggerFactory.getLogger(CaseService.class);

  private final CaseRepository repository;
  private final RetrySchedule schedule;
  private final Clock clock;

  CaseService(CaseRepository repository, RetrySchedule schedule, Clock clock) {
    this.repository = repository;
    this.schedule = schedule;
    this.clock = clock;
  }

  @Transactional
  public boolean open(
      String invoiceId, String subscriptionId, long amountMinor, String currency, String actor) {
    var now = clock.instant();
    var opened =
        new DunningCase(
            UUID.randomUUID(),
            invoiceId,
            subscriptionId,
            amountMinor,
            currency,
            schedule.open(now),
            now,
            now);
    if (!repository.insert(opened)) {
      return false;
    }
    record(opened.id(), null, opened, "PAYMENT_FAILED", actor);
    return true;
  }

  @Transactional
  public boolean recover(String invoiceId, String actor) {
    return repository
        .lockByInvoice(invoiceId)
        .map(found -> fire(found, Trigger.PAYMENT_SUCCEEDED, actor))
        .orElse(false);
  }

  @Transactional
  public void settle(UUID id, int attempt, ChargeResult result) {
    var current = repository.lock(id).orElseThrow();
    switch (result) {
      case APPROVED -> {
        if (!fire(current, Trigger.CHARGE_APPROVED, "scheduler")) {
          log.warn("charge approved for case {} which was already recovered, reconcile it", id);
        }
      }
      case DECLINED -> {
        if (current.state() instanceof CaseState.Retrying(var attempts, var _)
            && attempts == attempt - 1) {
          fire(current, Trigger.CHARGE_DECLINED, "scheduler");
          repository.releaseClaim(id);
        }
      }
    }
  }

  @Transactional
  public DunningCase command(UUID id, Trigger trigger, String actor) {
    var current = repository.lock(id).orElseThrow(CaseService::notFound);
    if (!fire(current, trigger, actor)) {
      throw new ResponseStatusException(
          CONFLICT, trigger + " is not allowed in state " + current.state().name());
    }
    return repository.find(id).orElseThrow();
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Detail detail(UUID id) {
    var found = repository.find(id).orElseThrow(CaseService::notFound);
    return new Detail(found, repository.history(id));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page page(CaseState.Name state, int page, int size) {
    return new Page(
        repository.findByState(state, size, (long) page * size), repository.countByState(state));
  }

  public record Detail(DunningCase dunningCase, List<CaseTransition> history) {}

  public record Page(List<DunningCase> cases, long total) {}

  private boolean fire(DunningCase current, Trigger trigger, String actor) {
    var now = clock.instant();
    var next = current.state().on(trigger, now, schedule);
    next.ifPresent(state -> {
      var moved = current.moveTo(state, now);
      repository.update(moved);
      record(current.id(), current.state(), moved, trigger.name(), actor);
    });
    return next.isPresent();
  }

  private void record(UUID id, CaseState from, DunningCase to, String cause, String actor) {
    repository.append(
        id,
        new CaseTransition(
            from == null ? null : from.name(),
            to.state().name(),
            cause,
            actor,
            to.state().attempts(),
            to.updatedAt()));
  }

  private static ResponseStatusException notFound() {
    return new ResponseStatusException(NOT_FOUND, "case not found");
  }
}
