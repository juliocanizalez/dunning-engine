package io.github.juliocanizalez.dunning.cases;

import io.github.juliocanizalez.dunning.domain.CaseState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class CaseRepository {

  private final JdbcClient jdbc;

  CaseRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<DunningCase> claimDue(Instant now, Instant leaseUntil) {
    return jdbc.sql(
            """
            update dunning_case set claimed_until = :leaseUntil
            where id = (
              select id from dunning_case
              where state = 'RETRYING'
                and next_attempt_at <= :now
                and (claimed_until is null or claimed_until <= :now)
              order by next_attempt_at
              limit 1
              for update skip locked)
            returning *
            """)
        .param("now", utc(now))
        .param("leaseUntil", utc(leaseUntil))
        .query(CaseRepository::map)
        .optional();
  }

  void releaseClaim(UUID id) {
    jdbc.sql("update dunning_case set claimed_until = null where id = :id")
        .param("id", id)
        .update();
  }

  Optional<DunningCase> find(UUID id) {
    return jdbc.sql("select * from dunning_case where id = :id")
        .param("id", id)
        .query(CaseRepository::map)
        .optional();
  }

  Optional<DunningCase> lock(UUID id) {
    return jdbc.sql("select * from dunning_case where id = :id for update")
        .param("id", id)
        .query(CaseRepository::map)
        .optional();
  }

  Optional<DunningCase> lockByInvoice(String invoiceId) {
    return jdbc.sql("select * from dunning_case where invoice_id = :invoiceId for update")
        .param("invoiceId", invoiceId)
        .query(CaseRepository::map)
        .optional();
  }

  boolean insert(DunningCase dunningCase) {
    return jdbc.sql(
                """
                insert into dunning_case (id, invoice_id, subscription_id, amount_minor, currency,
                  state, attempts, next_attempt_at, opened_at, updated_at)
                values (:id, :invoiceId, :subscriptionId, :amountMinor, :currency,
                  :state, :attempts, :nextAttemptAt, :openedAt, :updatedAt)
                on conflict (invoice_id) do nothing
                """)
            .param("id", dunningCase.id())
            .param("invoiceId", dunningCase.invoiceId())
            .param("subscriptionId", dunningCase.subscriptionId())
            .param("amountMinor", dunningCase.amountMinor())
            .param("currency", dunningCase.currency())
            .param("state", dunningCase.state().name().name())
            .param("attempts", dunningCase.state().attempts())
            .param("nextAttemptAt", nextAttemptAt(dunningCase.state()))
            .param("openedAt", utc(dunningCase.openedAt()))
            .param("updatedAt", utc(dunningCase.updatedAt()))
            .update()
        == 1;
  }

  void update(DunningCase dunningCase) {
    jdbc.sql(
            """
            update dunning_case
            set state = :state, attempts = :attempts, next_attempt_at = :nextAttemptAt,
              updated_at = :updatedAt
            where id = :id
            """)
        .param("id", dunningCase.id())
        .param("state", dunningCase.state().name().name())
        .param("attempts", dunningCase.state().attempts())
        .param("nextAttemptAt", nextAttemptAt(dunningCase.state()))
        .param("updatedAt", utc(dunningCase.updatedAt()))
        .update();
  }

  List<DunningCase> findByState(CaseState.Name state, int limit, long offset) {
    return jdbc.sql(
            """
            select * from dunning_case where state = :state
            order by opened_at desc, id limit :limit offset :offset
            """)
        .param("state", state.name())
        .param("limit", limit)
        .param("offset", offset)
        .query(CaseRepository::map)
        .list();
  }

  long countByState(CaseState.Name state) {
    return jdbc.sql("select count(*) from dunning_case where state = :state")
        .param("state", state.name())
        .query(Long.class)
        .single();
  }

  void append(UUID caseId, CaseTransition transition) {
    jdbc.sql(
            """
            insert into case_transition
              (case_id, from_state, to_state, cause, actor, attempts, occurred_at)
            values (:caseId, :from, :to, :cause, :actor, :attempts, :occurredAt)
            """)
        .param("caseId", caseId)
        .param("from", transition.from() == null ? null : transition.from().name())
        .param("to", transition.to().name())
        .param("cause", transition.cause())
        .param("actor", transition.actor())
        .param("attempts", transition.attempts())
        .param("occurredAt", utc(transition.occurredAt()))
        .update();
  }

  List<CaseTransition> history(UUID caseId) {
    return jdbc.sql("select * from case_transition where case_id = :caseId order by id")
        .param("caseId", caseId)
        .query((rs, row) -> {
          var from = rs.getString("from_state");
          return new CaseTransition(
              from == null ? null : CaseState.Name.valueOf(from),
              CaseState.Name.valueOf(rs.getString("to_state")),
              rs.getString("cause"),
              rs.getString("actor"),
              rs.getInt("attempts"),
              instant(rs, "occurred_at"));
        })
        .list();
  }

  private static DunningCase map(ResultSet rs, int row) throws SQLException {
    int attempts = rs.getInt("attempts");
    CaseState state =
        switch (CaseState.Name.valueOf(rs.getString("state"))) {
          case RETRYING -> new CaseState.Retrying(attempts, instant(rs, "next_attempt_at"));
          case SUSPENDED -> new CaseState.Suspended(attempts);
          case RECOVERED -> new CaseState.Recovered(attempts);
          case CANCELLED -> new CaseState.Cancelled(attempts);
        };
    return new DunningCase(
        rs.getObject("id", UUID.class),
        rs.getString("invoice_id"),
        rs.getString("subscription_id"),
        rs.getLong("amount_minor"),
        rs.getString("currency"),
        state,
        instant(rs, "opened_at"),
        instant(rs, "updated_at"));
  }

  private static OffsetDateTime nextAttemptAt(CaseState state) {
    return state instanceof CaseState.Retrying(var _, var next) ? utc(next) : null;
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, OffsetDateTime.class).toInstant();
  }
}
