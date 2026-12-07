package com.rugbell.data

import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

object Rules {
    private const val DAY_MS = 24L * 60 * 60 * 1000
    /** Dollar totals behind a net-buying veto must cover at least this many minutes of the hour. */
    private const val MIN_VETO_WINDOW_MIN = 30

    fun warnings(s: TokenSnap, nowMs: Long = System.currentTimeMillis()): List<Warning> {
        val out = mutableListOf<Warning>()
        if (s.mintAuthority == true) out += Warning("Mint authority", "Someone can still mint new supply.")
        if (s.freezeAuthority == true) out += Warning("Freeze authority", "Someone can freeze token accounts.")
        s.liquidityUsd?.let { if (it < 10_000) out += Warning("Thin liquidity", "Main pool holds ${usd(it)}.") }
        s.poolCreatedAtMs?.let { if (nowMs - it < 7 * DAY_MS) out += Warning("New pool", "Main pool is ${ago(nowMs - it)} old.") }
        s.top10Pct?.let { if (it > 80) out += Warning("Concentrated", "Top 10 wallets hold ${pct(it)}.") }
        return out
    }

    /**
     * In a constant-product pool, a price move alone changes the pool's USD liquidity by about sqrt(newPrice / oldPrice).
     * Returns how much more liquidity left than that (0.30 = 30% beyond the price effect), or null when it can't be told.
     */
    fun liquidityPulledFraction(prev: TokenSnap, cur: TokenSnap): Double? {
        val l0 = prev.liquidityUsd ?: return null
        val l1 = cur.liquidityUsd ?: return null
        if (l0 <= 0 || prev.poolAddress == null || prev.poolAddress != cur.poolAddress) return null
        val p0 = prev.priceUsd
        val p1 = cur.priceUsd
        val implied = if (p0 != null && p1 != null && p0 > 0 && p1 > 0) sqrt(p1 / p0) else 1.0
        return 1.0 - (l1 / l0) / implied
    }

    /** Compares the new reading with the previous one. Only real changes in the data can raise an alarm. */
    fun alarms(prev: TokenSnap?, cur: TokenSnap, sens: Sensitivity): List<Alarm> {
        val out = mutableListOf<Alarm>()
        if (prev != null) {
            liquidityPulledFraction(prev, cur)?.let { f ->
                if (f * 100 >= sens.liquidityPulledPct) {
                    val priceMove = if (prev.priceUsd != null && cur.priceUsd != null && prev.priceUsd > 0) (cur.priceUsd / prev.priceUsd - 1) * 100 else null
                    out += Alarm(cur.mint, cur.symbol, AlarmKind.LIQUIDITY_PULLED,
                        "${cur.symbol}: liquidity pulled from its main pool",
                        "Pool went from ${usd(prev.liquidityUsd)} to ${usd(cur.liquidityUsd)} in ${ago(cur.takenAtMs - prev.takenAtMs)}" +
                            (priceMove?.let { ", ${pct(f * 100)} more than the ${signedPct(it)} price move explains." } ?: "."))
                }
            }
            if (prev.top10Pct != null && cur.top10Pct != null) {
                val shift = cur.top10Pct - prev.top10Pct
                if (abs(shift) >= sens.holderShiftPts) {
                    out += if (shift < 0) {
                        Alarm(cur.mint, cur.symbol, AlarmKind.HOLDER_SHIFT,
                            "${cur.symbol}: large holders are exiting",
                            "Top 10 wallets went from ${pct(prev.top10Pct)} to ${pct(cur.top10Pct)} of supply.")
                    } else {
                        Alarm(cur.mint, cur.symbol, AlarmKind.HOLDER_SHIFT,
                            "${cur.symbol}: supply is concentrating",
                            "Top 10 wallets went from ${pct(prev.top10Pct)} to ${pct(cur.top10Pct)} of supply.")
                    }
                }
            }
        }
        // sell pressure: by count (many wallets selling) or by value (a few wallets selling a lot)
        val sells = cur.sells1h ?: 0
        val buys = cur.buys1h ?: 0
        // many small sellers into a few big buyers is not sell pressure: when the dollar totals cover at least half the
        // hour and show net buying, the count rule stays quiet (a few minutes of a busy pool's trades can't overrule it)
        val dollarsCoverEnough = cur.tradesWindowMin == null || cur.tradesWindowMin >= MIN_VETO_WINDOW_MIN
        val netBuyingByValue = cur.sellUsd1h != null && cur.buyUsd1h != null && dollarsCoverEnough && cur.sellUsd1h < cur.buyUsd1h
        val byCount = !netBuyingByValue && sells + buys >= sens.minTrades1h && run {
            val ratio = if (buys == 0) sells.toDouble() else sells.toDouble() / buys
            val sellers = cur.sellers1h ?: 0
            val buyers = cur.buyers1h ?: 0
            val walletRatio = if (buyers == 0) sellers.toDouble() else sellers.toDouble() / buyers
            ratio >= sens.sellRatio && walletRatio >= sens.sellRatio * 0.75
        }
        val sellUsd = cur.sellUsd1h ?: 0.0
        val buyUsd = cur.buyUsd1h ?: 0.0
        val byValue = sellUsd >= sens.minSellUsd1h && sellUsd >= sens.sellUsdRatio * buyUsd
        if (byCount || byValue) {
            val detail = buildString {
                append("Last hour: $sells sells vs $buys buys")
                if (cur.sellers1h != null && cur.buyers1h != null) append(", ${cur.sellers1h} sellers vs ${cur.buyers1h} buyers")
                if (cur.sellUsd1h != null && cur.buyUsd1h != null) {
                    append("; ${usd(sellUsd)} sold vs ${usd(buyUsd)} bought")
                    cur.tradesWindowMin?.let { append(" in the last $it min of trades") }
                }
                append(".")
            }
            // the title says which side fired: dollars (a few wallets selling a lot) or counts (many wallets selling)
            val title = if (byValue) "${cur.symbol}: selling outweighs buying" else "${cur.symbol}: sellers outnumber buyers"
            out += Alarm(cur.mint, cur.symbol, AlarmKind.SELL_PRESSURE, title, detail)
        }
        val maxSell = cur.maxSellUsd1h
        val liq = cur.liquidityUsd
        if (maxSell != null && liq != null && liq > 0) {
            val share = maxSell / liq * 100
            if (maxSell >= sens.minLargeSellUsd && share >= sens.largeSellPctOfLiquidity) {
                out += Alarm(cur.mint, cur.symbol, AlarmKind.LARGE_SELL,
                    "${cur.symbol}: one wallet sold ${usd(maxSell)}",
                    "A single sell in the last hour equal to ${pct(share)} of the main pool's liquidity (${usd(liq)}).")
            }
        }
        cur.change1hPct?.let {
            if (it <= sens.priceDrop1hPct) {
                out += Alarm(cur.mint, cur.symbol, AlarmKind.PRICE_DROP,
                    "${cur.symbol}: down ${pct(abs(it))} in an hour",
                    "Price in the main pool: ${price(cur.priceUsd)}.")
            }
        }
        return out
    }

    fun usd(v: Double?): String = when {
        v == null -> "n/a"
        v >= 1e9 -> String.format(Locale.US, "$%.2fB", v / 1e9)
        v >= 1e6 -> String.format(Locale.US, "$%.2fM", v / 1e6)
        v >= 1e3 -> String.format(Locale.US, "$%.1fK", v / 1e3)
        else -> String.format(Locale.US, "$%.0f", v)
    }

    fun price(v: Double?): String = when {
        v == null -> "n/a"
        v >= 1 -> String.format(Locale.US, "$%.4f", v)
        v >= 0.0001 -> String.format(Locale.US, "$%.6f", v)
        v <= 0 -> "$0"
        // tiny meme prices: four significant digits, no exponent ($0.00001543)
        else -> "$" + BigDecimal(v).round(MathContext(4)).stripTrailingZeros().toPlainString()
    }

    /** "1h", or "last 24 min" when a busy pool's trade list doesn't reach back a full hour. */
    fun tradesSpan(s: TokenSnap): String = s.tradesWindowMin?.let { "last $it min" } ?: "1h"

    fun pct(v: Double): String = String.format(Locale.US, "%.1f%%", v)

    fun signedPct(v: Double?): String = if (v == null) "n/a" else String.format(Locale.US, "%+.1f%%", v)

    fun ago(ms: Long): String {
        val m = ms / 60_000
        return when {
            m < 1 -> "moments"
            m < 60 -> "$m min"
            m < 48 * 60 -> "${m / 60} h"
            else -> "${m / (24 * 60)} days"
        }
    }
}
