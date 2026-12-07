package com.rugbell.data

/** One reading of a token, built only from Coingecko API onchain data (via the proxy). */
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

enum class AlarmKind { LIQUIDITY_DROP, SELL_PRESSURE, PRICE_DROP, HOLDER_CONCENTRATION }

enum class Sensitivity(
    val label: String,
    val liquidityDropPct: Double,
    val sellRatio: Double,
    val minTrades1h: Int,
    val priceDrop1hPct: Double,
    val top10JumpPts: Double,
) {
    NORMAL("Normal", 25.0, 2.0, 30, -20.0, 10.0),
    SENSITIVE("Sensitive", 5.0, 1.3, 10, -5.0, 2.0),
}
