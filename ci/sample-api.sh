#!/usr/bin/env bash
# Smoke test of the proxy against the live Coingecko API; keeps short samples for debugging (no keys in them).
set -u
P=http://localhost:8787
WIF=EKpQGSJtjMFqKZ9KQanSqYXRcF8fBopzLHYxdM65zcjm
POPCAT=7GCihgDB8fe6KNjn2MYtkzZcRjQy3t9GHdC8uHYmW2hr
curl -s "$P/v1/tokens?addresses=$WIF,$POPCAT" > out/sample-tokens.json
curl -s "$P/v1/info?address=$WIF" > out/sample-info.json
curl -s "$P/v1/holdings?owner=9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM" > out/sample-holdings.json
for f in out/sample-*.json; do echo "== $f: $(head -c 300 "$f")"; echo; done
