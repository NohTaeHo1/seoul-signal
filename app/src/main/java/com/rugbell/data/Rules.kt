package com.rugbell.data

import java.util.Locale
import kotlin.math.abs

object Rules {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun warnings(s: TokenSnap, nowMs: Long = System.currentTimeMillis()): List<Warning> {
        val out = mutableListOf<Warning>()
        if (s.mintAuthority == true) out += Warning("Mint authority", "Someone can still mint new supply.")
        if (s.freezeAuthority == true) out += Warning("Freeze authority", "Someone can freeze token accounts.")
        s.liquidityUsd?.let { if (it < 10_000) out += Warning("Thin liquidity", "Main pool holds ${usd(it)}.") }
        s.poolCreatedAtMs?.let { if (nowMs - it < 7 * DAY_MS) out += Warning("New pool", "Main pool is ${ageText(nowMs - it)} old.") }
        s.top10Pct?.let { if (it > 80) out += Warning("Concentrated", "Top 10 wallets hold ${pct(it)}.") }
        return out
    }

    /** Compares the new reading with the previous one. Only real changes in the data can raise an alarm. */
    fun alarms(prev: TokenSnap?, cur: TokenSnap, sens: Sensitivity): List<Alarm> {
        val out = mutableListOf<Alarm>()
        if (prev != null && prev.poolAddress == cur.poolAddress) {
            val a = prev.liquidityUsd
            val b = cur.liquidityUsd
            if (a != null && b != null && a > 0) {
                val dropPct = (a - b) / a * 100
                if (dropPct >= sens.liquidityDropPct) {
                    out += Alarm(cur.mint, cur.symbol, AlarmKind.LIQUIDITY_DROP,
                        "${cur.symbol}: liquidity down ${pct(dropPct)}",
                        "Main pool went from ${usd(a)} to ${usd(b)} since ${ago(cur.takenAtMs - prev.takenAtMs)} ago.")
                }
            }
        }
        val sells = cur.sells1h ?: 0
        val buys = cur.buys1h ?: 0
        if (sells + buys >= sens.minTrades1h) {
            val ratio = if (buys == 0) sells.toDouble() else sells.toDouble() / buys
            val sellers = cur.sellers1h ?: 0
            val buyers = cur.buyers1h ?: 0
            val walletRatio = if (buyers == 0) sellers.toDouble() else sellers.toDouble() / buyers
            if (ratio >= sens.sellRatio && walletRatio >= sens.sellRatio * 0.75) {
                out += Alarm(cur.mint, cur.symbol, AlarmKind.SELL_PRESSURE,
                    "${cur.symbol}: sellers outnumber buyers",
                    "Last hour: $sells sells vs $buys buys, $sellers sellers vs $buyers buyers.")
            }
        }
        cur.change1hPct?.let {
            if (it <= sens.priceDrop1hPct) {
                out += Alarm(cur.mint, cur.symbol, AlarmKind.PRICE_DROP,
                    "${cur.symbol}: down ${pct(abs(it))} in an hour",
                    "Price in the main pool: ${price(cur.priceUsd)}.")
            }
        }
        if (prev?.top10Pct != null && cur.top10Pct != null) {
            val jump = cur.top10Pct - prev.top10Pct
            if (jump >= sens.top10JumpPts) {
                out += Alarm(cur.mint, cur.symbol, AlarmKind.HOLDER_CONCENTRATION,
                    "${cur.symbol}: top 10 wallets now hold ${pct(cur.top10Pct)}",
                    "Up ${String.format(Locale.US, "%.1f", jump)} points from ${pct(prev.top10Pct)}.")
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
        else -> String.format(Locale.US, "$%.3e", v)
    }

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

    fun ageText(ms: Long): String = ago(ms)
}
