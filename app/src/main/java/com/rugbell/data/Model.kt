package com.rugbell.data

/** One reading of a token, built only from CoinGecko API onchain data (via the proxy). */
data class TokenSnap(
    val mint: String,
    val symbol: String,
    val name: String,
    val priceUsd: Double?,
    val fdvUsd: Double?,
    val volume24hUsd: Double?,
    val poolAddress: String?,
    val poolName: String?,
    val dex: String?,
    val poolCreatedAtMs: Long?,
    val liquidityUsd: Double?,
    val change1hPct: Double?,
    val change24hPct: Double?,
    val buys1h: Int?,
    val sells1h: Int?,
    val buyers1h: Int?,
    val sellers1h: Int?,
    /** From the main pool's recent trades: USD sold and bought in the last hour, and the largest single sell. */
    val sellUsd1h: Double? = null,
    val buyUsd1h: Double? = null,
    val maxSellUsd1h: Double? = null,
    /** Minutes of trades behind the dollar totals when a busy pool's list doesn't reach back a full hour; null = the full hour. */
    val tradesWindowMin: Int? = null,
    val holders: Long? = null,
    val top10Pct: Double? = null,
    val mintAuthority: Boolean? = null,
    val freezeAuthority: Boolean? = null,
    val infoAtMs: Long? = null,
    val takenAtMs: Long = System.currentTimeMillis(),
)

/** Static warnings shown on the card (not alarms). */
data class Warning(val label: String, val detail: String)

/** A change between two readings that crossed a threshold. */
data class Alarm(
    val mint: String,
    val symbol: String,
    val kind: AlarmKind,
    val title: String,
    val detail: String,
    val atMs: Long = System.currentTimeMillis(),
)

enum class AlarmKind { LIQUIDITY_PULLED, SELL_PRESSURE, LARGE_SELL, PRICE_DROP, HOLDER_SHIFT }

enum class Sensitivity(
    val label: String,
    /** liquidity fall beyond what the price move alone explains, between two checks */
    val liquidityPulledPct: Double,
    /** sells vs buys in the last hour, by count (with sellers vs buyers) */
    val sellRatio: Double,
    val minTrades1h: Int,
    /** USD sold vs USD bought in the last hour */
    val sellUsdRatio: Double,
    val minSellUsd1h: Double,
    /** a single sell as a share of main pool liquidity */
    val largeSellPctOfLiquidity: Double,
    val minLargeSellUsd: Double,
    val priceDrop1hPct: Double,
    /** top 10 wallets' share moving up or down by this many points */
    val holderShiftPts: Double,
) {
    NORMAL("Normal", 25.0, 2.0, 30, 3.0, 5_000.0, 5.0, 1_000.0, -20.0, 10.0),
    SENSITIVE("Sensitive", 5.0, 1.3, 10, 1.5, 500.0, 2.0, 200.0, -5.0, 2.0),
}
