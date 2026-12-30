# 3. Webhook verification, idempotency and ordering

## Status

Accepted

## Context

The webhook endpoint is public. Providers retry deliveries, so the same event arrives more than once, and a
success can arrive before the failure it follows.

## Decision

- The sender signs `<timestamp>.<raw body>` with HMAC-SHA256 and sends `X-Signature: t=<unix seconds>,v1=<hex>`.
  The body is verified before it is parsed, compared with `MessageDigest.isEqual`, capped at 16 KiB, and
  rejected if the timestamp is more than five minutes away from the server clock.
- The event id is the primary key of `webhook_event`. An insert that conflicts means the event was already
  handled, and the response is `200` with `DUPLICATE`. The insert and its effects share one transaction, so a
  failure rolls both back and the provider's retry is processed.
- A success is final for an invoice. A failure that arrives after a recorded success is ignored. This makes the
  outcome independent of delivery order without comparing provider timestamps.
- A transaction-scoped advisory lock on the invoice id serialises ingestion, so a failure and a success handled
  at the same moment cannot miss each other.

## Alternatives

- Verify after deserialising. Re-serialised JSON does not have the same bytes, and unauthenticated input would
  reach the parser.
- Order events by `occurredAt`. It depends on the provider's clocks and is not needed for these two event types.
- Deduplicate in memory or in a cache. It does not survive restarts or multiple instances.
- Mutual TLS or an OAuth2 token from the provider. Payment providers commonly sign with a shared secret.

## Consequences

- One shared secret, with no overlap window for rotation.
- Refunds and chargebacks would need their own event types, because they break the rule that success is final.
- `webhook_event` grows without bound and would need a retention policy.
