#!/usr/bin/env bash
# Smoke test of the proxy against the live CoinGecko API and Solana RPC; keeps short samples for debugging (no keys in them).
set -u
P=http://localhost:8787
WIF=EKpQGSJtjMFqKZ9KQanSqYXRcF8fBopzLHYxdM65zcjm
POPCAT=7GCihgDB8fe6KNjn2MYtkzZcRjQy3t9GHdC8uHYmW2hr
curl -s "$P/v1/tokens?addresses=$WIF,$POPCAT" > out/sample-tokens.json
curl -s "$P/v1/info?address=$WIF" > out/sample-info.json
curl -s "$P/v1/holdings?owner=9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM" > out/sample-holdings.json
curl -s "$P/v1/trending" > out/sample-trending.json
# trades of WIF's first top pool
POOL=$(python3 -I -c 'import json,sys; d=json.load(open(sys.argv[1])); print(next(p["id"].split("_",1)[1] for p in d.get("included",[]) if p.get("type")=="pool"))' out/sample-tokens.json 2>/dev/null || true)
if [ -n "$POOL" ]; then curl -s "$P/v1/trades?pool=$POOL" > out/sample-trades.json; fi
# Seeker Genesis Token check: one real holder (found onchain) and one wallet without an SGT
SGT_OWNER=$(timeout 90 python3 -I ci/find_sgt_holder.py 2>/dev/null || true)
echo "sgt holder found: ${SGT_OWNER:-none}"
if [ -n "$SGT_OWNER" ]; then curl -s "$P/v1/seeker?owner=$SGT_OWNER" > out/sample-seeker.json; fi
curl -s "$P/v1/seeker?owner=9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM" > out/sample-seeker-none.json
# the fallback RPC (used when the first public endpoint refuses the proxy host): same wallet calls through a second proxy pinned to it
SOLANA_RPC_URL=https://solana-rpc.publicnode.com PORT=8788 nohup node proxy/server.mjs > out/proxy-fallback.log 2>&1 &
sleep 2
curl -s "http://localhost:8788/v1/holdings?owner=9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM" > out/sample-fallback-holdings.json
if [ -n "$SGT_OWNER" ]; then curl -s "http://localhost:8788/v1/seeker?owner=$SGT_OWNER" > out/sample-fallback-seeker.json; fi
for f in out/sample-*.json; do echo "== $f: $(head -c 300 "$f")"; echo; done
