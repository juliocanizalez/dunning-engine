# 2. Claim due cases with a lease, charge outside the transaction

## Status

Accepted

## Context

Several instances run the scheduler at once. A case must not be charged twice. The gateway call is a network
call that can be slow, fail, or succeed without us learning the result.

## Decision

1. Claim one due case with a single `update ... where id = (select ... for update skip locked)` that sets
   `claimed_until` five minutes ahead. It commits immediately.
2. Call the gateway with no transaction open and with the idempotency key `<caseId>:<attempt>`.
3. Apply the result in a second transaction that locks the case row. A decline counts only if the case is still
   retrying and its attempt counter is the one the charge was made for. An approval is applied from any state
   except recovered, because the money has moved.

If the call throws or the process dies, the attempt counter has not moved. After the lease expires another run
claims the case and repeats the charge with the same key.

No transaction is held across the gateway call. Holding the row lock for the duration would be simpler, but it
ties a database connection to the provider's latency, blocks webhooks and admin commands for that case, and a
rollback after a successful charge would still lose the result.

## Alternatives

- Hold the row lock across the call, for the reasons above.
- A distributed lock or a single elected leader. It adds infrastructure and still needs idempotency keys for
  crashes.
- Claim in batches. The lease would have to cover the whole batch; one case per claim keeps it equal to one call.

## Consequences

- Correctness depends on the provider honouring idempotency keys, and on the gateway client timing out well
  before the lease does.
- After an unknown outcome the case waits for the lease before it is tried again.
- An admin can cancel or force a retry while a charge is in flight; step 3 decides what the late result means.
