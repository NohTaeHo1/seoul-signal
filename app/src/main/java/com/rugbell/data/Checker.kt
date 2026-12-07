package com.rugbell.data

/**
 * One pass over the watchlist: fetch fresh readings, compare with the last ones, record alarms.
 * Used both by the background worker and by "Check now".
 */
class Checker(private val api: Api, private val store: Store) {

    data class Result(val snaps: Map<String, TokenSnap>, val newAlarms: List<Alarm>, val error: String? = null)

    suspend fun run(nowMs: Long = System.currentTimeMillis()): Result {
        val mints = store.watchlist
        if (mints.isEmpty()) return Result(emptyMap(), emptyList())
        val fresh = try {
            api.tokens(mints)
        } catch (e: Exception) {
            return Result(mints.mapNotNull { store.snapshot(it) }.associateBy { it.mint }, emptyList(), e.message ?: "network error")
        }
        val sens = store.sensitivity
        val out = mutableMapOf<String, TokenSnap>()
        val alarms = mutableListOf<Alarm>()
        for (mint in mints) {
            var cur = fresh[mint] ?: continue
            val prev = store.snapshot(mint)
            // who is selling, in dollars: the main pool's trades in the last hour
            cur.poolAddress?.let { pool ->
                runCatching { api.trades(pool, nowMs) }.getOrNull()?.let { t ->
                    cur = cur.copy(sellUsd1h = t.sellUsd1h, buyUsd1h = t.buyUsd1h, maxSellUsd1h = t.maxSellUsd1h, tradesWindowMin = t.windowMin)
                }
            }
            // holders and authorities change slowly: refresh them at most hourly, otherwise carry them over
            val carried = cur.copy(holders = prev?.holders, top10Pct = prev?.top10Pct, mintAuthority = prev?.mintAuthority,
                freezeAuthority = prev?.freezeAuthority, infoAtMs = prev?.infoAtMs)
            val infoAt = prev?.infoAtMs
            val infoStale = infoAt == null || nowMs - infoAt > 60 * 60 * 1000
            cur = if (infoStale) {
                val got = runCatching { api.info(mint) }.getOrNull()
                if (got != null) {
                    cur.copy(holders = got.first, top10Pct = got.second, mintAuthority = got.third.first,
                        freezeAuthority = got.third.second, infoAtMs = nowMs)
                } else carried
            } else carried
            for (a in Rules.alarms(prev, cur, sens)) {
                if (nowMs - store.lastFired(mint, a.kind) < 2 * 60 * 60 * 1000) continue
                store.markFired(mint, a.kind, nowMs)
                alarms += a
            }
            store.saveSnapshot(cur)
            out[mint] = cur
        }
        store.lastCheckMs = nowMs
        if (alarms.isNotEmpty()) store.alarms = store.alarms + alarms
        return Result(out, alarms)
    }
}
