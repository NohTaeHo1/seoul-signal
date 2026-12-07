package com.rugbell.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local state: the watchlist, the last reading per token, recent alarms and settings. Nothing leaves the phone. */
class Store(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("rugbell", Context.MODE_PRIVATE)

    var watchlist: List<String>
        get() = p.getString("watch", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = p.edit().putString("watch", v.distinct().joinToString(",")).apply()

    fun add(mints: Collection<String>): Int {
        val cur = watchlist
        val added = mints.filter { it !in cur }
        if (added.isNotEmpty()) watchlist = cur + added
        return added.size
    }

    fun remove(mint: String) {
        watchlist = watchlist - mint
    }

    var sensitivity: Sensitivity
        get() = runCatching { Sensitivity.valueOf(p.getString("sens", Sensitivity.NORMAL.name)!!) }.getOrDefault(Sensitivity.NORMAL)
        set(v) = p.edit().putString("sens", v.name).apply()

    var verifiedWallet: String?
        get() = p.getString("verified", null)
        set(v) = p.edit().putString("verified", v).apply()

    /** A Seeker Genesis Token found in the verified wallet (checked onchain), or null. */
    var seekerGenesis: String?
        get() = p.getString("sgt", null)
        set(v) = p.edit().putString("sgt", v).apply()

    var lastCheckMs: Long
        get() = p.getLong("lastCheck", 0)
        set(v) = p.edit().putLong("lastCheck", v).apply()

    fun snapshot(mint: String): TokenSnap? = p.getString("snap_$mint", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

    fun saveSnapshot(s: TokenSnap) = p.edit().putString("snap_${s.mint}", toJson(s).toString()).apply()

    /** When an alarm of this kind last fired for this token, to avoid repeating it every 15 minutes. */
    fun lastFired(mint: String, kind: AlarmKind): Long = p.getLong("fired_${mint}_${kind.name}", 0)

    fun markFired(mint: String, kind: AlarmKind, atMs: Long) = p.edit().putLong("fired_${mint}_${kind.name}", atMs).apply()

    var alarms: List<Alarm>
        get() = runCatching {
            val a = JSONArray(p.getString("alarms", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Alarm(o.getString("mint"), o.getString("symbol"), AlarmKind.valueOf(o.getString("kind")), o.getString("title"), o.getString("detail"), o.getLong("at"))
            }
        }.getOrDefault(emptyList())
        set(v) {
            val a = JSONArray()
            v.takeLast(50).forEach {
                a.put(JSONObject().put("mint", it.mint).put("symbol", it.symbol).put("kind", it.kind.name).put("title", it.title).put("detail", it.detail).put("at", it.atMs))
            }
            p.edit().putString("alarms", a.toString()).apply()
        }

    private fun toJson(s: TokenSnap) = JSONObject().apply {
        put("mint", s.mint); put("symbol", s.symbol); put("name", s.name)
        putOpt("price", s.priceUsd); putOpt("fdv", s.fdvUsd); putOpt("vol24", s.volume24hUsd)
        putOpt("pool", s.poolAddress); putOpt("poolName", s.poolName); putOpt("dex", s.dex); putOpt("poolAt", s.poolCreatedAtMs)
        putOpt("liq", s.liquidityUsd); putOpt("c1h", s.change1hPct); putOpt("c24h", s.change24hPct)
        putOpt("b1h", s.buys1h); putOpt("s1h", s.sells1h); putOpt("by1h", s.buyers1h); putOpt("sl1h", s.sellers1h)
        putOpt("sellUsd", s.sellUsd1h); putOpt("buyUsd", s.buyUsd1h); putOpt("maxSell", s.maxSellUsd1h); putOpt("tradesWin", s.tradesWindowMin)
        putOpt("holders", s.holders); putOpt("top10", s.top10Pct); putOpt("mintA", s.mintAuthority); putOpt("freezeA", s.freezeAuthority)
        putOpt("infoAt", s.infoAtMs); put("t", s.takenAtMs)
    }

    private fun fromJson(o: JSONObject) = TokenSnap(
        mint = o.getString("mint"), symbol = o.optString("symbol"), name = o.optString("name"),
        priceUsd = o.optDoubleOrNull("price"), fdvUsd = o.optDoubleOrNull("fdv"), volume24hUsd = o.optDoubleOrNull("vol24"),
        poolAddress = o.optString("pool").ifBlank { null }, poolName = o.optString("poolName").ifBlank { null }, dex = o.optString("dex").ifBlank { null },
        poolCreatedAtMs = o.optDoubleOrNull("poolAt")?.toLong(),
        liquidityUsd = o.optDoubleOrNull("liq"), change1hPct = o.optDoubleOrNull("c1h"), change24hPct = o.optDoubleOrNull("c24h"),
        buys1h = o.optIntOrNull("b1h"), sells1h = o.optIntOrNull("s1h"), buyers1h = o.optIntOrNull("by1h"), sellers1h = o.optIntOrNull("sl1h"),
        sellUsd1h = o.optDoubleOrNull("sellUsd"), buyUsd1h = o.optDoubleOrNull("buyUsd"), maxSellUsd1h = o.optDoubleOrNull("maxSell"), tradesWindowMin = o.optIntOrNull("tradesWin"),
        holders = o.optDoubleOrNull("holders")?.toLong(), top10Pct = o.optDoubleOrNull("top10"),
        mintAuthority = if (o.has("mintA")) o.optBoolean("mintA") else null,
        freezeAuthority = if (o.has("freezeA")) o.optBoolean("freezeA") else null,
        infoAtMs = o.optDoubleOrNull("infoAt")?.toLong(),
        takenAtMs = o.optLong("t"),
    )
}
