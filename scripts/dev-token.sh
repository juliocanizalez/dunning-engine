#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

scope="${1:-billing:read billing:admin}"

mkdir -p keys
if [[ ! -f keys/private.pem ]]; then
  (umask 077 && openssl genrsa -out keys/private.pem 2048 2>/dev/null)
  openssl rsa -in keys/private.pem -pubout -out keys/public.pem 2>/dev/null
fi

base64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

now=$(date +%s)
header=$(printf '{"alg":"RS256","typ":"JWT"}' | base64url)
claims=$(printf '{"sub":"dev@example.test","aud":"dunning-engine","scope":"%s","exp":%d}' \
  "$scope" "$((now + 3600))" | base64url)
signature=$(printf '%s.%s' "$header" "$claims" |
  openssl dgst -sha256 -sign keys/private.pem | base64url)

printf '%s.%s.%s\n' "$header" "$claims" "$signature"
