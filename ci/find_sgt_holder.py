#!/usr/bin/env python3
"""Finds one wallet that holds a Seeker Genesis Token, to test the proxy's /v1/seeker check against real chain data.

Recent transactions that touch the SGT group account are SGT mints; their post-transaction Token-2022 balances
name the receiving wallet. Prints that wallet address, or exits 1. Public Solana RPC only, no keys.
"""
import json
import sys
import time
import urllib.request

RPC = "https://api.mainnet-beta.solana.com"
SGT_GROUP = "GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te"
TOKEN_2022 = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"


def rpc(method, params):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode()
    req = urllib.request.Request(RPC, data=body, headers={"content-type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r).get("result")


def main():
    sigs = rpc("getSignaturesForAddress", [SGT_GROUP, {"limit": 20}]) or []
    for s in sigs:
        if s.get("err"):
            continue
        time.sleep(0.5)
        try:
            tx = rpc("getTransaction", [s["signature"], {"encoding": "jsonParsed", "maxSupportedTransactionVersion": 0}])
        except Exception:
            continue
        for b in ((tx or {}).get("meta") or {}).get("postTokenBalances") or []:
            amount = float((b.get("uiTokenAmount") or {}).get("uiAmount") or 0)
            if b.get("programId") == TOKEN_2022 and b.get("owner") and amount > 0:
                print(b["owner"])
                return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
