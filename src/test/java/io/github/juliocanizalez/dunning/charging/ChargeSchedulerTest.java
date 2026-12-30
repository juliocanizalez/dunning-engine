package io.github.juliocanizalez.dunning.charging;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.juliocanizalez.dunning.IntegrationTest;
import io.github.juliocanizalez.dunning.cases.CaseRepository;
import io.github.juliocanizalez.dunning.cases.CaseService;
import io.github.juliocanizalez.dunning.domain.Trigger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ChargeSchedulerTest extends IntegrationTest {

  @Autowired ChargeScheduler scheduler;
  @Autowired CaseRepository repository;
  @Autowired CaseService service;
  @Autowired DataSource dataSource;

  @Test
  void charges_nothing_before_the_first_retry_is_due() throws Exception {
    openCase("inv_1");

    clock.advance(Duration.ofDays(1).minusSeconds(1));
    scheduler.chargeDueCases();

    assertThat(gateway.keys()).isEmpty();
  }

  @Test
  void recovers_a_case_when_the_due_charge_is_approved() throws Exception {
    var id = openCase("inv_1");

    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @Test
  void charges_on_days_1_3_5_and_7_with_a_new_key_each_time_then_suspends() throws Exception {
    var id = openCase("inv_1");
    gateway.respond(c -> ChargeResult.DECLINED);
    var chargedOnDays = new ArrayList<Integer>();

    for (int day = 1; day <= 30; day++) {
      clock.set(START.plus(Duration.ofDays(day)));
      int before = gateway.keys().size();
      scheduler.chargeDueCases();
      if (gateway.keys().size() > before) {
        chargedOnDays.add(day);
      }
    }

    assertThat(chargedOnDays).containsExactly(1, 3, 5, 7);
    assertThat(gateway.keys()).containsExactly(id + ":1", id + ":2", id + ":3", id + ":4");
    assertThat(stateOf(id)).isEqualTo("SUSPENDED");
  }

  @Test
  void holds_no_transaction_while_calling_the_gateway() throws Exception {
    openCase("inv_1");
    var inTransaction = new ArrayList<Boolean>();
    gateway.respond(c -> {
      inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
      return ChargeResult.APPROVED;
    });

    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    assertThat(inTransaction).containsExactly(false);
  }

  @Test
  void reuses_the_idempotency_key_after_the_lease_when_the_outcome_is_unknown() throws Exception {
    var id = openCase("inv_1");
    gateway.respond(c -> {
      throw new IllegalStateException("gateway timeout");
    });
    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    clock.advance(Duration.ofMinutes(5).minusSeconds(1));
    scheduler.chargeDueCases();
    assertThat(gateway.keys()).containsExactly(id + ":1");

    gateway.respond(c -> ChargeResult.APPROVED);
    clock.advance(Duration.ofSeconds(1));
    scheduler.chargeDueCases();

    assertThat(gateway.keys()).containsExactly(id + ":1", id + ":1");
    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @Test
  void keeps_charging_other_cases_when_one_charge_fails() throws Exception {
    var broken = openCase("inv_broken");
    clock.advance(Duration.ofSeconds(1));
    var healthy = openCase("inv_ok");
    gateway.respond(c -> {
      if (c.id().equals(broken)) {
        throw new IllegalStateException("gateway timeout");
      }
      return ChargeResult.APPROVED;
    });

    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    assertThat(stateOf(broken)).isEqualTo("RETRYING");
    assertThat(stateOf(healthy)).isEqualTo("RECOVERED");
  }

  @Test
  void counts_a_declined_attempt_only_once_when_its_result_is_delivered_twice() throws Exception {
    var id = openCase("inv_1");

    service.settle(id, 1, ChargeResult.DECLINED);
    service.settle(id, 1, ChargeResult.DECLINED);

    assertThat(attemptsOf(id)).isEqualTo(1);
  }

  @Test
  void records_a_recovery_when_a_charge_is_approved_after_an_admin_cancelled() throws Exception {
    var id = openCase("inv_1");
    gateway.respond(c -> {
      service.command(id, Trigger.CANCEL, "ops@example.test");
      return ChargeResult.APPROVED;
    });

    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    assertThat(stateOf(id)).isEqualTo("RECOVERED");
  }

  @Test
  void keeps_a_case_cancelled_when_the_charge_in_flight_is_declined() throws Exception {
    var id = openCase("inv_1");
    gateway.respond(c -> {
      service.command(id, Trigger.CANCEL, "ops@example.test");
      return ChargeResult.DECLINED;
    });

    clock.advance(Duration.ofDays(1));
    scheduler.chargeDueCases();

    assertThat(stateOf(id)).isEqualTo("CANCELLED");
    assertThat(attemptsOf(id)).isZero();
  }

  @Test
  void does_not_charge_a_cancelled_or_recovered_case() throws Exception {
    var cancelled = openCase("inv_1");
    openCase("inv_2");
    service.command(cancelled, Trigger.CANCEL, "ops@example.test");
    deliver(succeeded("evt_s", "inv_2"));

    clock.advance(Duration.ofDays(30));
    scheduler.chargeDueCases();

    assertThat(gateway.keys()).isEmpty();
  }

  @Test
  void never_charges_a_case_twice_when_two_schedulers_run_together() throws Exception {
    int cases = 20;
    for (int i = 0; i < cases; i++) {
      openCase("inv_" + i);
    }
    var bothCharging = new CyclicBarrier(2);
    var arrived = new ThreadLocal<Boolean>();
    gateway.respond(c -> {
      if (arrived.get() == null) {
        arrived.set(true);
        await(bothCharging);
      }
      return ChargeResult.APPROVED;
    });
    clock.advance(Duration.ofDays(1));

    try (var pool = Executors.newFixedThreadPool(2)) {
      var first = pool.submit(scheduler::chargeDueCases);
      var second = pool.submit(scheduler::chargeDueCases);
      first.get(30, TimeUnit.SECONDS);
      second.get(30, TimeUnit.SECONDS);
    }

    assertThat(bothCharging.isBroken()).isFalse();
    assertThat(gateway.keys()).hasSize(cases).doesNotHaveDuplicates();
    assertThat(
            jdbc.sql("select count(*) from dunning_case where state = 'RECOVERED'")
                .query(Integer.class)
                .single())
        .isEqualTo(cases);
  }

  @Test
  void skips_a_case_locked_by_another_instance_without_waiting() throws Exception {
    var locked = openCase("inv_1");
    clock.advance(Duration.ofSeconds(1));
    var free = openCase("inv_2");
    clock.advance(Duration.ofDays(1));

    try (var other = dataSource.getConnection();
        var pool = Executors.newSingleThreadExecutor()) {
      other.setAutoCommit(false);
      try (var statement =
          other.prepareStatement("select 1 from dunning_case where id = ? for update")) {
        statement.setObject(1, locked);
        statement.executeQuery();
        var now = clock.instant();

        var claim = pool.submit(() -> repository.claimDue(now, now.plusSeconds(300)));

        assertThat(claim.get(10, TimeUnit.SECONDS)).get().extracting("id").isEqualTo(free);
      } finally {
        other.rollback();
      }
    }
  }

  private int attemptsOf(UUID id) {
    return jdbc.sql("select attempts from dunning_case where id = :id")
        .param("id", id)
        .query(Integer.class)
        .single();
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
