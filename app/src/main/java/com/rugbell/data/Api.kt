package com.rugbell.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.OffsetDateTime

/**
 * Talks to the app's own proxy, which calls the CoinGecko API with a key the app never sees.
 * All market data on screen comes from these calls ("Data provided by CoinGecko").
 */
class Api(private val baseUrl: String) {

    private suspend fun get(path: String): JSONObject = withContext(Dispatchers.IO) {
        val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("accept", "application/json")
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiException("HTTP $code ${body.take(120)}")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Price, liquidity and the main pool's activity for up to 30 mints. Unknown mints are simply absent. */
    suspend fun tokens(mints: List<String>): Map<String, TokenSnap> {
        val out = mutableMapOf<String, TokenSnap>()
        for (chunk in mints.distinct().chunked(30)) {
            val j = get("/v1/tokens?addresses=" + enc(chunk.joinToString(",")))
            val pools = mutableMapOf<String, JSONObject>()
            j.optJSONArray("included")?.forEachObject { p -> if (p.optString("type") == "pool") pools[p.optString("id")] = p }
            j.optJSONArray("data")?.forEachObject { t ->
                val a = t.optJSONObject("attributes") ?: return@forEachObject
                val mint = a.optString("address")
                val poolIds = mutableListOf<String>()
                t.optJSONObject("relationships")?.optJSONObject("top_pools")?.optJSONArray("data")?.forEachObject { poolIds += it.optString("id") }
                val candidates = poolIds.mapNotNull { pools[it] }
                val main = candidates
                    .filter { baseMint(it) == mint }
                    .maxByOrNull { it.optJSONObject("attributes")?.optDoubleOrNull("reserve_in_usd") ?: 0.0 }
                    ?: candidates.firstOrNull()
                out[mint] = snapFrom(mint, a, main)
            }
        }
        return out
    }

    /** Holders, top 10 share and authorities for one mint (cached by the proxy for an hour). */
    suspend fun info(mint: String): Triple<Long?, Double?, Pair<Boolean?, Boolean?>> {
        val a = get("/v1/info?address=" + enc(mint)).optJSONObject("data")?.optJSONObject("attributes")
            ?: return Triple(null, null, null to null)
        val h = a.optJSONObject("holders")
        val holders = h?.optDoubleOrNull("count")?.toLong()
        val top10 = h?.optJSONObject("distribution_percentage")?.optDoubleOrNull("top_10")
        return Triple(holders, top10, authority(a, "mint_authority") to authority(a, "freeze_authority"))
    }

    /** Pool addresses (e.g. from a shared DEX link) resolved to their base token mint. */
    suspend fun poolBaseMints(pools: List<String>): List<String> {
        if (pools.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        for (chunk in pools.distinct().chunked(30)) {
            get("/v1/pools?addresses=" + enc(chunk.joinToString(","))).optJSONArray("data")?.forEachObject { p ->
                baseMint(p)?.let { out += it }
            }
        }
        return out.distinct()
    }

    /** [windowMin] is set when the trades returned cover less than the hour (a busy pool: the API caps the list). */
    data class TradeStats(val sellUsd1h: Double, val buyUsd1h: Double, val maxSellUsd1h: Double, val windowMin: Int?)

    /** The main pool's trades in the last hour (from its most recent trades): USD sold, USD bought, largest sell. */
    suspend fun trades(pool: String, nowMs: Long = System.currentTimeMillis()): TradeStats {
        var sell = 0.0
        var buy = 0.0
        var maxSell = 0.0
        var count = 0
        var oldest = Long.MAX_VALUE
        get("/v1/trades?pool=" + enc(pool)).optJSONArray("data")?.forEachObject { t ->
            val a = t.optJSONObject("attributes") ?: return@forEachObject
            val ts = runCatching { OffsetDateTime.parse(a.optString("block_timestamp")).toInstant().toEpochMilli() }.getOrNull() ?: return@forEachObject
            count++
            if (ts < oldest) oldest = ts
            if (nowMs - ts > HOUR_MS || a.optBoolean("is_anomalous", false)) return@forEachObject
            val usd = a.optDoubleOrNull("volume_in_usd") ?: return@forEachObject
            when (a.optString("kind")) {
                "sell" -> { sell += usd; if (usd > maxSell) maxSell = usd }
                "buy" -> buy += usd
            }
        }
        val truncated = count >= TRADES_CAP && nowMs - oldest < HOUR_MS
        return TradeStats(sell, buy, maxSell, if (truncated) ((nowMs - oldest) / 60_000).toInt().coerceAtLeast(1) else null)
    }

    /** Base tokens of today's trending Solana pools on CoinGecko, for trying the app without a funded wallet. */
    suspend fun trending(): List<String> {
        val out = mutableListOf<String>()
        get("/v1/trending").optJSONArray("data")?.forEachObject { p -> baseMint(p)?.let { out += it } }
        return out.filter { it !in STABLES && it != WSOL }.distinct()
    }

    /** Seeker Genesis Token mints held by the wallet (verified onchain by the proxy through Token-2022 group membership). */
    suspend fun seekerGenesis(owner: String): List<String> {
        val out = mutableListOf<String>()
        get("/v1/seeker?owner=" + enc(owner)).optJSONArray("sgt")?.let { a -> for (i in 0 until a.length()) out += a.optString(i) }
        return out
    }

    /** SPL token balances of a wallet (Solana mainnet RPC via the proxy). */
    suspend fun holdings(owner: String): List<String> {
        val out = mutableListOf<String>()
        get("/v1/holdings?owner=" + enc(owner)).optJSONArray("tokens")?.forEachObject { out += it.optString("mint") }
        return out.filter { it.isNotBlank() && it !in STABLES && it != WSOL }.distinct()
    }

    private fun authority(a: JSONObject, key: String): Boolean? {
        if (!a.has(key) || a.isNull(key)) return null
        val v = a.optString(key).trim().lowercase()
        return !(v == "" || v == "no" || v == "none" || v == "null" || v == "false")
    }

    private fun baseMint(pool: JSONObject): String? =
        pool.optJSONObject("relationships")?.optJSONObject("base_token")?.optJSONObject("data")?.optString("id")
            ?.substringAfter("solana_", "")?.takeIf { it.isNotBlank() }

    private fun snapFrom(mint: String, a: JSONObject, pool: JSONObject?): TokenSnap {
        val pa = pool?.optJSONObject("attributes")
        val tx1h = pa?.optJSONObject("transactions")?.optJSONObject("h1")
        val chg = pa?.optJSONObject("price_change_percentage")
        val dexId = pool?.optJSONObject("relationships")?.optJSONObject("dex")?.optJSONObject("data")?.optString("id")
        return TokenSnap(
            mint = mint,
            symbol = a.optString("symbol").ifBlank { mint.take(4) },
            name = a.optString("name"),
            priceUsd = a.optDoubleOrNull("price_usd"),
            fdvUsd = a.optDoubleOrNull("fdv_usd"),
            volume24hUsd = a.optJSONObject("volume_usd")?.optDoubleOrNull("h24"),
            poolAddress = pa?.optString("address"),
            poolName = pa?.optString("name"),
            dex = dexId,
            poolCreatedAtMs = pa?.optString("pool_created_at")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() },
            liquidityUsd = pa?.optDoubleOrNull("reserve_in_usd"),
            change1hPct = chg?.optDoubleOrNull("h1"),
            change24hPct = chg?.optDoubleOrNull("h24"),
            buys1h = tx1h?.optIntOrNull("buys"),
            sells1h = tx1h?.optIntOrNull("sells"),
            buyers1h = tx1h?.optIntOrNull("buyers"),
            sellers1h = tx1h?.optIntOrNull("sellers"),
        )
    }

    companion object {
        val STABLES = setOf(
            "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v", // USDC
            "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB", // USDT
        )
        const val WSOL = "So11111111111111111111111111111111111111112"
        private const val HOUR_MS = 60 * 60 * 1000L
        /** CoinGecko returns at most the latest 300 trades of a pool (seen in CI samples: exactly 300 for a busy pool). */
        private const val TRADES_CAP = 300
        /** SKR, the Solana Mobile ecosystem token (docs.solanamobile.com/solana-mobile-stack/skr) */
        const val SKR = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"
        private val B58 = Regex("[1-9A-HJ-NP-Za-km-z]{32,44}")

        /** Solana-looking addresses in shared text (a mint, or a pool from a DEX link). */
        fun addressesIn(text: String): List<String> = B58.findAll(text).map { it.value }.distinct().toList()
    }
}

class ApiException(msg: String) : Exception(msg)

inline fun JSONArray.forEachObject(f: (JSONObject) -> Unit) {
    for (i in 0 until length()) optJSONObject(i)?.let(f)
}

fun JSONObject.optDoubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val v = opt(key)
    return when (v) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }
}

fun JSONObject.optIntOrNull(key: String): Int? = optDoubleOrNull(key)?.toInt()
