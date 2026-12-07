# Rugbell

**Rug alarms for the Solana tokens you hold.** Rugbell watches the long-tail tokens in your wallet and wakes you up when one starts to go wrong: liquidity pulled from its main pool, sellers piling in, one wallet dumping a large bag, a sharp drop within the hour, or the top holders suddenly moving.

A native Android app for Solana Mobile (Seeker), built for the Long Tail hackathon (Seeker Mobile Apps track). Market data: CoinGecko API. Wallet: Seeker Connect / Mobile Wallet Adapter.

> Status: in active development during the hackathon (Dec 2026). APK and demo video link are added below as they are ready.

| Alarms first | Notifications | Home screen widget | Why it fired |
|---|---|---|---|
| <img src="docs/screenshots/1-alarms.png" width="200" alt="Home screen: recent alarms and risk cards"> | <img src="docs/screenshots/2-notifications.png" width="200" alt="Alarm notifications grouped"> | <img src="docs/screenshots/3-widget.png" width="200" alt="Home screen widget with the riskiest tokens"> | <img src="docs/screenshots/4-detail.png" width="200" alt="Token detail opened from a notification"> |

Screenshots from the CI demo run (Android emulator, MWA Fake Wallet, live CoinGecko data on Dec 7, 2026, build v0.2.4).

## The problem

Long-tail tokens on Solana can lose most of their liquidity in minutes. Holders usually find out hours later, from a chart. Price alerts don't help much: by the time the price alert fires, the pool is already empty. The earlier signals are in the onchain data (liquidity leaving the pool, more sellers than buyers, holder concentration) and they need watching while you sleep. A browser tab can't do that. A phone can.

## What it does

- **Connect and prove it's your wallet.** Connect with Seeker Connect (Mobile Wallet Adapter), then sign one Sign in with Solana style message. Rugbell reads your token balances and adds them to the watchlist. It never asks to move funds.
- **Add tokens from anywhere.** Share a post, a contract address or a DEX pool link to Rugbell from X, Telegram or a browser (Android share sheet), or paste a mint. Pool links are resolved to the pool's token.
- **Plain-language risk cards.** Price, 1h change, main-pool liquidity, sells vs buys in the last hour, holders and top 10 share, mint and freeze authority, pool age.
- **Background alarms.** Every 15 minutes (Android's minimum for periodic work), even with the app closed, Rugbell compares the new reading with the last one and sends a notification when a rule fires.
- **Two sensitivity levels**, with every threshold shown on screen.

### Alarm rules

| Alarm | Fires when (Normal) | Sensitive |
|---|---|---|
| Liquidity pulled | 25% of the main pool's USD liquidity left between two checks **beyond what the price move explains** (same pool; see below) | 5% |
| Sell pressure | in the last hour, by trades ("sellers outnumber buyers"): sells 2x buys and sellers 1.5x buyers, at least 30 trades, unless the dollar totals (over at least 30 minutes of trades) show net buying; **or** by dollars ("selling outweighs buying"): USD sold 3x USD bought, at least $5K sold | 1.3x / 10 trades, or 1.5x / $500 |
| Large sell | one sell in the last hour worth at least 5% of the main pool's liquidity (and at least $1K) | 2% / $200 |
| Sharp drop | main pool price down 20% in an hour | 5% |
| Holder shift | top 10 wallets' share of supply moves 10 points, either way: up means supply is concentrating, down means large holders are exiting | 2 points |

Why the price adjustment: in a constant-product pool, a price fall alone lowers the pool's USD liquidity (by about the square root of the price ratio) without anyone removing anything. Rugbell computes `1 - (L1 / L0) / sqrt(P1 / P0)` and alarms only on that excess, so a normal dump is reported as a drop, and a real pull as a pull.

Card warnings (not alarms): mint authority present, freeze authority present, main pool under $10K, main pool younger than 7 days, top 10 wallets above 80%.

Alarms come only from real changes in the data. Nothing is simulated, in the app or in the demo.

## How CoinGecko API is used

All market and token data comes from the CoinGecko API onchain (GeckoTerminal) endpoints for the `solana` network, called through the app's own proxy:

| Proxy route | CoinGecko endpoint | Used for |
|---|---|---|
| `/v1/tokens` | `/onchain/networks/solana/tokens/multi/{addresses}?include=top_pools` | price, FDV, 24h volume, and each token's top pools in one call for up to 30 tokens; the deepest pool where the token is the base token becomes its main pool (liquidity, 1h/24h change, 1h buys/sells/buyers/sellers, pool age) |
| `/v1/info` | `/onchain/networks/solana/tokens/{address}/info` | holders, top 10 share, mint authority, freeze authority (refreshed at most hourly per token) |
| `/v1/pools` | `/onchain/networks/solana/pools/multi/{addresses}` | resolving a shared DEX pool link to its base token |
| `/v1/trades` | `/onchain/networks/solana/pools/{address}/trades` | the main pool's trades in the last hour: USD sold vs bought and the largest single sell (value-based sell pressure, large sell alarm) |
| `/v1/trending` | `/onchain/networks/solana/trending_pools` | "Try it" starter list for a wallet with nothing to watch yet: base tokens of today's trending Solana pools, plus SKR |

Data is attributed as "Data provided by CoinGecko" on every screen and notification that shows it.

## How Solana Mobile is used

- **Seeker Connect / Mobile Wallet Adapter** (`com.solanamobile:seeker-connect`): connect, authorization caching and restore, and `signMessages` for the sign-in message that proves wallet ownership before its holdings are imported. Tested end to end against the Mobile Wallet Adapter **Fake Wallet** on an emulator in CI.
- **Onchain data:** the connected wallet's SPL token balances (Token and Token-2022 programs, `getTokenAccountsByOwner` on mainnet) define the watchlist.
- **Seeker Genesis Token badge:** after sign-in, the proxy checks the wallet's Token-2022 mints onchain (`getMultipleAccounts`, TokenGroupMember extension pointing at the SGT group `GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te`) and the app shows a "Seeker Genesis Token holder" badge.
- **SKR:** the starter list always includes SKR (`SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3`), so Seeker owners can watch the ecosystem token from the first minute.
- **Phone-only features:** background checks with WorkManager, high-priority notifications with their own vibration pattern, a home screen widget (Glance) with your riskiest tokens and why each one is flagged, and the Android share sheet as an input.
- Scaffolded with the Solana Mobile CLI from the official Kotlin template:
  `npx solana-mobile@latest create rugbell --template gh:solana-mobile/templates/mobile/kotlin-compose-minimal` (first commit of this repo is the unmodified CLI output).

## Architecture

```
Android app (Kotlin, Jetpack Compose)            Proxy (Cloudflare Worker, proxy/worker.mjs)
  Seeker Connect (MWA) ── wallet: connect, sign     holds COINGECKO_API_KEY (never in the APK)
  WorkManager (15 min) ─┐                           7 read-only routes, input validation, short cache
  Share sheet / paste ──┼── HTTPS ──────────────►   ├─► CoinGecko API (onchain, solana)
  Notifications ◄───────┘                           └─► Solana RPC (token balances)
```

- `app/src/main/java/com/rugbell/data/Rules.kt`: alarm rules and card warnings (unit tested in `app/src/test`).
- `data/Checker.kt`: one pass over the watchlist (fetch, compare with the last reading, record alarms, avoid repeats for 2 hours).
- `work/Watch.kt`: background worker and notifications.
- `proxy/worker.mjs`: the proxy; `proxy/server.mjs` runs the same code on Node for development and CI.
- `.github/workflows/android.yml`: unit tests, release APK, then a scripted run on an emulator with the Fake Wallet against the live API, recorded to video.

## Run it yourself

Requirements: JDK 17+ (21 recommended), Android SDK (compileSdk 37), Node 22 for the local proxy.

```bash
# 1. proxy (keeps your CoinGecko key out of the app)
cp .env.example .env            # put your key in .env
set -a; . ./.env; set +a
node proxy/server.mjs           # listens on :8787

# 2. app, pointing at the proxy (10.0.2.2 is the host as seen from the Android emulator)
./gradlew assembleDebug -PproxyUrl=http://10.0.2.2:8787
adb install app/build/outputs/apk/debug/app-debug.apk
```

Deploy the proxy as a Cloudflare Worker (`proxy/worker.mjs`, secret `COINGECKO_API_KEY`) and build the release APK with `-PproxyUrl=https://<your-worker>.workers.dev`.

For the wallet flow on an emulator, install the Fake Wallet from the [Mobile Wallet Adapter releases](https://github.com/solana-mobile/mobile-wallet-adapter/releases) (`fakewallet-v1-debug.apk`).

## Limits

- Android runs periodic background work at most every 15 minutes, and may delay it in battery saver or Doze. A liquidity pull that completes inside one interval is reported on the next check.
- "Main pool" is the deepest pool where the token is the base token among its top pools; liquidity elsewhere is not tracked.
- The price adjustment for liquidity assumes a constant-product pool and ignores SOL's own move between two checks. For concentrated-liquidity pools (CLMM, DLMM) it is an approximation.
- Holder data and authorities come from CoinGecko's token info and can lag; top 10 wallets can include exchange and pool wallets.
- The trades endpoint returns a pool's most recent trades (up to 300 within 24 hours, per CoinGecko's docs), so for a very busy pool the "last hour" dollar totals may cover only the most recent part of the hour.
- The app does not trade. It tells you when to look.

## Attribution

Data provided by [CoinGecko](https://www.coingecko.com/en/api). Wallet integration by Solana Mobile Seeker Connect / Mobile Wallet Adapter.
