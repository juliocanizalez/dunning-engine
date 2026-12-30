# dunning-engine

[![ci](https://github.com/juliocanizalez/dunning-engine/actions/workflows/ci.yml/badge.svg)](https://github.com/juliocanizalez/dunning-engine/actions/workflows/ci.yml)
[![release](https://github.com/juliocanizalez/dunning-engine/actions/workflows/release.yml/badge.svg)](https://github.com/juliocanizalez/dunning-engine/releases)

A service that recovers failed subscription payments. A signed webhook reports a failed payment, the service
opens a dunning case, charges again on days 1, 3, 5 and 7, and suspends the case if all four attempts are
declined. A successful payment recovers the case at any point. It is small on purpose: the interesting parts are
what happens when events arrive twice or out of order, when several instances run at once, and when a charge has
an unknown outcome. The payment gateway is simulated.

Java 25, Spring Boot 4, PostgreSQL, Flyway, Spring Security (OAuth2 resource server), Testcontainers.

## Quick start

Needs JDK 25, Docker, `openssl` and `curl`. Ports 8080 and 5440 must be free.

```bash
docker compose up -d --wait
./scripts/dev-token.sh > /dev/null
openssl rand -hex 32 > keys/webhook-secret
export DUNNING_WEBHOOK_SECRET=$(cat keys/webhook-secret)
./mvnw -q package -DskipTests
java -jar target/dunning-engine-0.1.0.jar --spring.profiles.active=local
```

`dev-token.sh` creates an RSA key pair in `keys/` (gitignored) and prints a token valid for one hour. Pass scopes
as the first argument, for example `./scripts/dev-token.sh billing:read`. The `local` profile and these scripts
are for development only. The simulated gateway declines any invoice id ending in `-declined` and approves the
rest.

## Usage

In a second terminal:

```bash
export DUNNING_WEBHOOK_SECRET=$(cat keys/webhook-secret)
TOKEN=$(./scripts/dev-token.sh)

./scripts/send-webhook.sh failed inv_1001 evt_1
./scripts/send-webhook.sh failed inv_2002-declined evt_2
./scripts/send-webhook.sh failed inv_2002-declined evt_2
curl -s -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/cases?state=RETRYING'
```

```text
{"outcome":"OPENED"}
{"outcome":"OPENED"}
{"outcome":"DUPLICATE"}
{"items":[{"id":"b8d84a48-4ff0-434e-ab69-9836391ae731","invoiceId":"inv_2002-declined",...
```

The first retry is a day away. Force it, using the `id` from the list, and wait for the scheduler (it polls every
10 seconds):

```bash
ID=b8d84a48-4ff0-434e-ab69-9836391ae731
curl -s -X POST -H "Authorization: Bearer $TOKEN" http://localhost:8080/cases/$ID/retry
sleep 12
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/cases/$ID
```

The history from that call, formatted:

```json
[
  {"from": null, "to": "RETRYING", "cause": "PAYMENT_FAILED", "actor": "webhook", "attempts": 0,
   "occurredAt": "2026-12-30T20:17:10.133298Z"},
  {"from": "RETRYING", "to": "RETRYING", "cause": "FORCE_RETRY", "actor": "dev@example.test", "attempts": 0,
   "occurredAt": "2026-12-30T20:17:10.251742Z"},
  {"from": "RETRYING", "to": "RETRYING", "cause": "CHARGE_DECLINED", "actor": "scheduler", "attempts": 1,
   "occurredAt": "2026-12-30T20:17:19.397998Z"}
]
```

A success recovers the case, after which admin commands are refused:

```bash
./scripts/send-webhook.sh succeeded inv_2002-declined evt_3
curl -s -X POST -H "Authorization: Bearer $TOKEN" http://localhost:8080/cases/$ID/cancel
```

```text
{"outcome":"RECOVERED"}
{"detail":"CANCEL is not allowed in state RECOVERED","status":409,"title":"Conflict"}
```

## API

| Method and path | Access |
|---|---|
| `POST /webhooks/payments` | HMAC signature in `X-Signature` |
| `GET /cases?state=RETRYING&page=0&size=20` | scope `billing:read`, size up to 100 |
| `GET /cases/{id}` (with history) | scope `billing:read` |
| `POST /cases/{id}/cancel` | scope `billing:admin` |
| `POST /cases/{id}/retry` | scope `billing:admin` |

Everything else is denied. Tokens must be RS256 JWTs with `sub`, `exp` and `aud=dunning-engine`.

Webhook body: `id`, `type` (`payment.failed` or `payment.succeeded`) and `invoiceId`; a failure also carries
`subscriptionId`, `amountMinor` and `currency`.

## Configuration

Outside local development, do not use the `local` profile. Set `DUNNING_WEBHOOK_SECRET` (at least 32 bytes),
`SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` and
`SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI`. The retry schedule is `dunning.retry-delays`, the gaps
between attempts (default `1d,2d,2d,2d`).

## Architecture

```mermaid
flowchart LR
  P[Payment provider] -->|signed webhook| W[Webhook ingestion]
  A[Operator] -->|JWT| C[Case API]
  W --> S[Case service]
  C --> S
  S --> DB[(PostgreSQL)]
  J[Scheduler] -->|claim with skip locked| DB
  J -->|idempotency key| G[Payment gateway port]
  J -->|result| S
```

```mermaid
stateDiagram-v2
  [*] --> RETRYING: payment failed
  RETRYING --> RETRYING: declined or forced retry
  RETRYING --> SUSPENDED: last retry declined
  SUSPENDED --> RETRYING: forced retry
  RETRYING --> CANCELLED: cancel
  SUSPENDED --> CANCELLED: cancel
  RETRYING --> RECOVERED: paid
  SUSPENDED --> RECOVERED: paid
  CANCELLED --> RECOVERED: paid
  RECOVERED --> [*]
```

History is append-only: database triggers reject `update`, `delete` and `truncate` on the transition table.

## Design decisions

- [Explicit state machine instead of a workflow engine](docs/adr/0001-explicit-state-machine.md)
- [Claim due cases with a lease, charge outside the transaction](docs/adr/0002-claim-with-a-lease.md)
- [Webhook verification, idempotency and ordering](docs/adr/0003-webhook-verification-and-idempotency.md)

## Testing

```bash
./mvnw spotless:check verify
```

Needs Docker: integration tests run against a real PostgreSQL through Testcontainers, with an injected clock that
the tests move forward. They cover every state and trigger pair, signature and replay rejection, `401` and `403`
cases, the retry schedule, unknown charge outcomes, commands issued while a charge is in flight, two schedulers
running together, and a failure and success delivered at the same moment.

## Known limits

- The gateway is simulated. A real one needs idempotency key support and a client timeout well under the
  five-minute lease.
- A charge that keeps failing with an error is retried after every lease, with no cap and no alert.
- If the invoice is paid through another channel while a charge is in flight, preventing a second charge is up to
  the provider.
- A forced retry uses up one attempt of the schedule.
- Refunds and chargebacks are not modelled.
- One webhook secret, no rotation window. No rate limiting; put it behind a gateway that does it.
- No metrics or health endpoint.

At larger scale: charge several claimed cases concurrently, publish state changes through an outbox so that
notifications and access suspension can react, switch to keyset pagination, and expire old webhook events.

## License

[MIT](LICENSE)
