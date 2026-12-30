# 1. Explicit state machine instead of a workflow engine

## Status

Accepted

## Context

A dunning case has four states (retrying, suspended, recovered, cancelled), five triggers and one timer. The
rules must be easy to read, every illegal move must be rejected, and support staff need to see why a case
ended up where it is.

## Decision

Model the states as a sealed interface with one record per state, and put every transition in one
pattern-matching switch (`CaseState.on`). The switch is exhaustive over states and triggers without a default
branch, so adding either one fails compilation until each combination is decided. The function is pure: it takes
the state, the trigger, the time and the retry schedule, and returns the next state or nothing. Persisting the
new state and appending to the history table happen in one database transaction.

## Alternatives

- A workflow engine such as Temporal or Camunda. It gives durable timers, retries and a history viewer, but it
  adds a server to run and moves the business rules into the engine's programming model. One timer per case
  does not justify that.
- A state machine library. It replaces one switch with configuration that the compiler cannot check for
  completeness.
- Status flags updated wherever needed. Illegal combinations become possible and there is no single place to
  read the rules.

## Consequences

- The full transition table is unit tested without a database.
- Timers, retries and recovery from crashes are our responsibility (see ADR 2).
- Multi-step flows with compensation, for example emails, grace periods and plan downgrades with their own
  timers, would be a reason to revisit this and adopt an engine.
