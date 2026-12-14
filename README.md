# Seoul Signal

**A radar for Korean demand on Solana tokens. It shows which Solana tokens Korea is really chasing, what an Upbit KRW listing actually did to Solana tokens since April 2026, and which long-tail Solana tokens look like the ones Upbit and Bithumb already list.**

Live site: https://nohtaeho1.github.io/seoul-signal/ · Demo video (2:38): https://youtu.be/0iJK5N7kUoo · Track: **Analytics, Data & Media** · Long Tail hackathon (CoinGecko × Superteam, December 2026)

![Seoul Signal overview](docs/screenshot-overview.png)

## The problem

Korean exchanges are among the largest retail venues in crypto, and their prices usually sit above global prices: the "kimchi premium". Most dashboards stop at that headline number, which falls short in three ways:

1. **Most of the premium is the dollar, not the token.** On 7 December 2026, when this was built, USDT itself traded about 4% above the USD/KRW rate on Upbit (the live site shows today's figure). Nearly every Solana token on Upbit showed a premium between +4.1% and +4.9%, so the headline number tells you about Korean dollar demand, not about the token.
2. **"Listed in Korea" is folklore, not data.** Everyone has heard of the Upbit listing pump, but few people have measured it for Solana tokens, against SOL, from the exchange's own notices.
3. **It says nothing about the long tail.** Korea lists only a few dozen Solana tokens. The question traders and token teams actually ask is the reverse: *which Solana tokens look like the ones Korea lists, but have no KRW market?*

Seoul Signal answers all three with CoinGecko data and refreshes itself through GitHub Actions (hourly with a paid key, every three hours with a free Demo key).

## Who it's for

* **Traders who watch Korea.** Which Solana tokens is Korean money actually in today, once the dollar premium is removed? Where does Upbit trade above or below the Solana DEX price?
* **Solana token teams and BD leads.** What do Korea-listed Solana tokens look like (liquidity, holders, global listings), and what did a KRW listing actually do to price and volume for tokens like theirs?
* **Analysts and writers.** Sourced numbers that link back to Upbit's own notices, plus a share card for posts about Korea and Solana.

## What it shows

| Section | What you learn |
|---|---|
| **Baseline kimchi premium** | USDT on Upbit and Bithumb compared with CoinGecko's USD/KRW rate. This is the cost of dollars in Korea. |
| **Korea-driven Solana tokens** | For every Solana-ecosystem token with a KRW market: Korean share of global volume, **extra premium** above the USDT baseline, and the Upbit price against the **onchain Solana DEX price**. |
| **The Seoul effect** | Every Upbit KRW listing notice since April 2026, read from Upbit's announcement API. Tokens listed **on the Solana network** (network and contract come from the notice itself) get an event study: price against SOL on day 1, 7 and 30 after the notice, the volume jump on listing day, market cap 30 days before, and today's Korean share. Plus a count of Upbit KRW listings by network. |
| **Outside Seoul: the look-alike list** | Solana-native crypto tokens with no KRW market (tokenized stocks and ETFs, funds, stablecoins, and LP or yield tokens are left out, since Korean exchanges do not list them as tokens), scored on five traits that today's Korea-listed Solana tokens share: global CEX listings, onchain DEX liquidity, holder count, market cap and volume. Onchain risk flags (mint authority, freeze authority, honeypot, top-10 concentration) are shown and filtered by default. |
| **Over time** | The baseline and SOL's extra premium, one point per hourly snapshot. |
| **Share card** | Two 1200×675 PNG cards: today's signal, and the Seoul effect (the listing study's medians). Plus a one-click X post with an auto-written line. |
| **Open data** | The listing study and the full look-alike list download as CSV, straight from the JSON the page reads. |

The watchlist describes resemblance. It does **not** predict listings, and the page says so.

![The Seoul effect: price against SOL around each Upbit KRW listing notice](docs/screenshot-effect.png)

![Outside Seoul: Solana-native tokens with no KRW market, scored on five traits](docs/screenshot-watchlist.png)

## How the CoinGecko API is used

All market data comes from the CoinGecko API. The pipeline works with an Analyst/Pro key, a Demo key (on a slower schedule that fits the monthly budget), or keyless:

| Endpoint | Used for |
|---|---|
| `/exchange_rates` | USD/KRW reference rate for the baseline |
| `/coins/markets?category=solana-ecosystem` | The Solana token universe: global price, volume, market cap, 24h and 7d change |
| `/exchanges/upbit/tickers`, `/exchanges/bithumb/tickers` | Every KRW market: last price, converted USD price, volume, staleness. (CoinGecko marks most KRW tickers `is_anomaly`, probably because of the premium itself, so those are kept and real outliers are flagged by the price-gap check instead.) |
| `/coins/{id}/market_chart` | Daily price, volume and market cap around each Upbit listing (Seoul effect), with SOL as the benchmark |
| `/exchanges/{binance,okex,bybit_spot,gdax}/tickers?coin_ids=` | Which global exchanges list each token (watchlist trait) |
| `/coins/list?include_platform=true` | Solana mint address for each token; a token whose only platform is Solana counts as Solana-native |
| `/coins/{id}` | Home chain (`asset_platform_id`) for multichain tokens, cached |
| `/onchain/simple/networks/solana/token_price/{mints}` | Onchain Solana DEX price, total reserve (liquidity) and DEX volume |
| `/onchain/networks/solana/tokens/{mint}/info` | Holder count, top-10 concentration, mint and freeze authority, honeypot flag |

**Other sources, credited where they appear:** Upbit's public announcement API (listing notices), the Upbit and Bithumb public market lists, and Bithumb's public ticker. CoinGecko tracks every Upbit KRW market but only about a fifth of Bithumb's (97 of 487 when this was built). The market lists keep any KRW-listed symbol out of the watchlist. The Bithumb ticker fills in price and volume for Solana tokens CoinGecko does not track on Bithumb, matched by symbol and name, and those rows are labelled.

The browser's **Refresh live prices** button calls the public CoinGecko API directly (`/exchange_rates`, `/exchanges/upbit/tickers`, `/simple/price`), so the headline numbers can be checked against the live market at any time.

## How Solana is used

* The whole universe is **Solana tokens**, matched to their **Solana mint addresses**. CoinGecko's Solana ecosystem category also contains multichain tokens (Chainlink, Aave, Ethena and others), so each Korea-listed token is checked for the network Korea actually moves it on: Bithumb's public network list first, then the network named in Upbit's listing notice, then CoinGecko's home chain (`asset_platform_id` from `/coins/{id}`, cached). Tokens Korea moves on another chain are flagged and hidden by default. Watchlist candidates must have Solana as their home chain.
* **Onchain Solana DEX data** (CoinGecko onchain API) drives two features: the Upbit vs Solana DEX gap for Korea-listed tokens, and the liquidity and holder checks behind the long-tail watchlist.
* **Mint accounts read straight from Solana.** Every run, the pipeline reads each watchlist candidate's mint account from Solana mainnet RPC (`getMultipleAccounts`, jsonParsed, 100 mints per call, no key). Mint and freeze authority come from the chain itself, not a cache, and Token-2022 mints are tagged. CoinGecko's token info is the fallback if the RPC call fails.
* **The Seoul effect only counts listings on the Solana network.** Upbit's notice states the deposit network and links the Solana contract; events are matched to CoinGecko by that mint address. (Example: SPX6900 is in CoinGecko's Solana ecosystem category, but Upbit listed it on Ethereum, so it is excluded.)
* Every token links to its mint on Solscan.

## Architecture

```
GitHub Actions (hourly, pwsh)          GitHub Pages (static)
  pipeline/snapshot.ps1  ──writes──▶  data/latest.json      ──▶  index.html + assets/app.js
  CoinGecko API (key in secret)        data/watchlist.json        (reads JSON, renders tables,
  Upbit announcement API               data/listings.json          charts and share card)
                                       data/history.json
                                       data/tokeninfo.json, mints.json (caches)
```

* **Light run (hourly):** FX, Solana markets, Korean tickers, onchain prices for Korea-listed tokens (~15 calls).
* **Full run (every 6 hours):** adds the watchlist (global CEX listings, onchain prices for candidates, token info) and the listing study. Token info is cached for 24 hours and settled listing windows are never refetched, so a full run stays near 100 calls.
* With a Demo key, scheduled runs drop to every 3 hours and full runs to twice a day.
* The API key lives only in the `COINGECKO_API_KEY` repository secret. It is never written to the data files or the page.

## Run it yourself

Quick look, no key needed: the repository already contains the latest `data/*.json`, so you can serve it as it is.

```bash
git clone https://github.com/NohTaeHo1/seoul-signal && cd seoul-signal
python3 -m http.server 8080              # or any static server, then open http://localhost:8080
```

Fresh data: the pipeline needs PowerShell 7 (or Windows PowerShell 5.1) and nothing else.

```bash
git clone https://github.com/NohTaeHo1/seoul-signal && cd seoul-signal
cp .env.example .env            # optional: add your CoinGecko key
# load the key into the environment, for example:
export COINGECKO_API_KEY=your_key_here   # PowerShell: $env:COINGECKO_API_KEY = 'your_key_here'
pwsh ./pipeline/snapshot.ps1 -Mode full  # writes data/*.json
python3 -m http.server 8080              # or any static server, then open http://localhost:8080
```

Without a key, the pipeline uses the keyless public CoinGecko API, and GeckoTerminal (CoinGecko's public onchain API) for the onchain endpoints. It runs more slowly because of rate limits.

To deploy your own copy: fork, add the `COINGECKO_API_KEY` secret, set **Settings → Pages → Source** to *GitHub Actions*, and run the `snapshot` workflow.

## Definitions

* **Baseline premium** = Upbit USDT/KRW ÷ CoinGecko USD/KRW − 1
* **Extra premium** = (1 + token premium) ÷ (1 + baseline) − 1, with token premium = Upbit price in USD ÷ CoinGecko global price − 1
* **vs Solana DEX** = (Upbit price in USD ÷ onchain Solana DEX price) ÷ (1 + baseline) − 1. A gap beyond ±50% almost always means the onchain price belongs to another pool or a bridged copy, so it is hidden and the row is tagged *dex price mismatch*.
* **Korean share** = (Upbit + Bithumb KRW volume) ÷ (CoinGecko global 24h volume + any Bithumb volume read from Bithumb's own API, which CoinGecko's global figure does not include). Values above 100% are flagged as a volume mismatch and hidden by default.
* **Watchlist traits:** a trait counts when a candidate is at least the 25th percentile of the Korea-listed Solana tokens for that measure. The global CEX trait means at least two of Binance, OKX, Bybit and Coinbase.
* **Seoul effect:** day N return = daily price N days after the notice ÷ daily price on the notice day − 1 (CoinGecko daily points, 00:00 UTC). vs SOL = (1 + token return) ÷ (1 + SOL return) − 1. Volume × = global 24h volume on listing day ÷ average of the 7 days before. Notices are dated by first publication.

## Limits

* CoinGecko's reported global volume and the exchange ticker volume come from different aggregations, so shares are approximate.
* Bithumb rows added from Bithumb's own API are matched to CoinGecko coins by symbol and name. A wrong match is possible but unlikely; the watchlist exclusion uses the symbol alone, so it errs on the side of leaving a token out.
* Tokens that launched within 30 days of their Upbit notice mix launch hype into the listing move. They are labelled, and the page also shows the medians without them.
* The listing study uses daily data and about a dozen events. It describes what happened; it is not a forecast. It covers Upbit only (Bithumb notices are not read yet).
* History starts when the pipeline first ran (December 2026).
* Thin or stale Korean markets are flagged rather than silently mixed in.

## Built during the hackathon

Everything in this repository was built from 7 December 2026 (Korea time; the first data run is stamped 6 December UTC), within the Long Tail build window. It was built with the help of an AI coding assistant (Anthropic Claude).

## Attribution

Data provided by [CoinGecko](https://www.coingecko.com). Not financial advice.
