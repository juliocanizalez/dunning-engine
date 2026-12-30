#!/usr/bin/env bash
set -euo pipefail
: "${DUNNING_WEBHOOK_SECRET:?export DUNNING_WEBHOOK_SECRET first}"

usage="usage: send-webhook.sh failed|succeeded <invoice-id> [event-id]"
type="${1:?$usage}"
invoice="${2:?$usage}"
event="${3:-evt_$(openssl rand -hex 8)}"

case "$type" in
  failed)
    body=$(printf '{"id":"%s","type":"payment.failed","invoiceId":"%s","subscriptionId":"sub_demo","amountMinor":4900,"currency":"USD"}' \
      "$event" "$invoice")
    ;;
  succeeded)
    body=$(printf '{"id":"%s","type":"payment.succeeded","invoiceId":"%s"}' "$event" "$invoice")
    ;;
  *)
    echo "$usage" >&2
    exit 1
    ;;
esac

timestamp=$(date +%s)
signature=$(printf '%s.%s' "$timestamp" "$body" |
  openssl dgst -sha256 -hmac "$DUNNING_WEBHOOK_SECRET" | awk '{print $NF}')

curl -sS -X POST http://localhost:8080/webhooks/payments \
  -H 'Content-Type: application/json' \
  -H "X-Signature: t=$timestamp,v1=$signature" \
  -d "$body"
echo
