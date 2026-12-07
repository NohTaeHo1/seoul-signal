"""Feasibility probe: can CoinGecko onchain trades show sandwich attacks on Solana swaps?

For a few trending Solana pools, groups recent trades by slot and looks for an address that both buys and sells
in the same slot as someone else's trade (the classic sandwich shape). Then checks the wallet-trades and
pool-trades-range endpoints for one example. Prints a summary; raw samples go to out/ (no keys in them).
"""
import collections
import datetime as dt
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

KEY = os.environ.get("COINGECKO_API_KEY", "")
BASE = "https://pro-api.coingecko.com/api/v3"
os.makedirs("out", exist_ok=True)


def get(path, **q):
    url = BASE + path + ("?" + urllib.parse.urlencode(q) if q else "")
    for attempt in range(4):
        req = urllib.request.Request(url, headers={"accept": "application/json", "x-cg-pro-api-key": KEY})
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 429:
                time.sleep(3 + attempt * 3)
                continue
            print("HTTP", e.code, path, e.read()[:200].decode("utf-8", "replace"))
            return None
    return None


def save(name, obj):
    with open(os.path.join("out", name), "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=1)


def f(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return 0.0


trending = get("/onchain/networks/solana/trending_pools") or {"data": []}
pools = [p["attributes"]["address"] for p in trending["data"]][:10]
names = {p["attributes"]["address"]: p["attributes"].get("name") for p in trending["data"]}
print("pools:", len(pools))

examples = []
total_trades = 0
for addr in pools:
    tr = get(f"/onchain/networks/solana/pools/{addr}/trades") or {"data": []}
    trades = [t["attributes"] | {"id": t["id"]} for t in tr["data"]]
    total_trades += len(trades)
    if trades and addr == pools[0]:
        save("sample-pool-trades.json", trades[:20])
    by_slot = collections.defaultdict(list)
    for a in trades:
        by_slot[a["block_number"]].append(a)
    multi = sum(1 for s in by_slot.values() if len(s) >= 3)
    found = 0
    for slot, ts in by_slot.items():
        kinds = collections.defaultdict(set)
        for a in ts:
            kinds[a["tx_from_address"]].add(a["kind"])
        attackers = [w for w, k in kinds.items() if k == {"buy", "sell"}]
        for att in attackers:
            victims = [a for a in ts if a["tx_from_address"] != att]
            if not victims:
                continue
            legs = [a for a in ts if a["tx_from_address"] == att]
            profit = sum(f(a["volume_in_usd"]) for a in legs if a["kind"] == "sell") - sum(f(a["volume_in_usd"]) for a in legs if a["kind"] == "buy")
            found += 1
            examples.append({
                "pool": addr, "pool_name": names.get(addr), "slot": slot, "attacker": att, "attacker_profit_usd": round(profit, 4),
                "legs": [{"id": a["id"], "kind": a["kind"], "usd": a["volume_in_usd"], "tx": a["tx_hash"]} for a in legs],
                "victims": [{"id": a["id"], "wallet": a["tx_from_address"], "kind": a["kind"], "usd": a["volume_in_usd"], "tx": a["tx_hash"]} for a in victims],
            })
    span = ""
    if trades:
        span = trades[-1]["block_timestamp"] + " .. " + trades[0]["block_timestamp"]
    print(f"{names.get(addr)}: trades {len(trades)} ({span}), slots with 3+ trades {multi}, sandwich-shaped slots {found}")

print("total trades", total_trades, "sandwich-shaped", len(examples))
save("examples.json", examples)
for e in examples[:8]:
    print(json.dumps({k: e[k] for k in ("pool_name", "slot", "attacker_profit_usd")}), "legs", [(l["kind"], l["usd"][:8]) for l in e["legs"]], "victims", [(v["kind"], v["usd"][:8]) for v in e["victims"]][:3])
    print("   ids:", [l["id"][-40:] for l in e["legs"]], [v["id"][-40:] for v in e["victims"]][:2])

# wallet trades and the range endpoint, for one victim
if examples:
    ex = max(examples, key=lambda e: e["attacker_profit_usd"])
    victim = ex["victims"][0]["wallet"]
    wt = get(f"/onchain/networks/solana/wallets/{victim}/trades", per_page=50)
    if wt:
        rows = wt.get("data", [])
        print("wallet trades for a victim:", len(rows), "next_cursor", bool(wt.get("meta", {}).get("next_cursor")))
        print("   victim tx in wallet trades:", any(r["attributes"]["tx_hash"] == ex["victims"][0]["tx"] for r in rows))
        save("sample-wallet-trades.json", rows[:10])
    t0 = None
    for r in (wt or {}).get("data", []):
        if r["attributes"]["tx_hash"] == ex["victims"][0]["tx"]:
            t0 = r["attributes"]["block_timestamp"]
    if t0 is None:
        t0 = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    t = dt.datetime.strptime(t0, "%Y-%m-%dT%H:%M:%SZ")
    fr = (t - dt.timedelta(minutes=2)).strftime("%Y-%m-%dT%H:%M")
    to = (t + dt.timedelta(minutes=2)).strftime("%Y-%m-%dT%H:%M")
    rg = get(f"/onchain/networks/solana/pools/{ex['pool']}/trades/range", **{"from": fr, "to": to, "per_page": 300})
    if rg:
        rows = rg.get("data", [])
        print(f"range {fr}..{to}: {len(rows)} trades, next_cursor {bool(rg.get('meta', {}).get('next_cursor'))}")
        save("sample-range.json", rows[:30])
print("done")
