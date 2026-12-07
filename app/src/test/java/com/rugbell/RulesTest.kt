package com.rugbell

import com.rugbell.data.AlarmKind
import com.rugbell.data.Rules
import com.rugbell.data.Sensitivity
import com.rugbell.data.TokenSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private fun snap(
        liq: Double? = 100_000.0, buys: Int? = 50, sells: Int? = 50, buyers: Int? = 40, sellers: Int? = 40,
        c1h: Double? = 0.0, top10: Double? = 40.0, pool: String = "P1", t: Long = 1_000_000L,
    ) = TokenSnap(
        mint = "M", symbol = "TKN", name = "Token", priceUsd = 0.01, fdvUsd = null, volume24hUsd = null,
        poolAddress = pool, poolName = "TKN / SOL", dex = "raydium", poolCreatedAtMs = null, liquidityUsd = liq,
        change1hPct = c1h, change24hPct = null, buys1h = buys, sells1h = sells, buyers1h = buyers, sellers1h = sellers,
        top10Pct = top10, takenAtMs = t,
    )

    @Test
    fun calmTokenRaisesNothing() {
        assertTrue(Rules.alarms(snap(), snap(t = 2_000_000L), Sensitivity.NORMAL).isEmpty())
    }

    @Test
    fun liquidityPullIsCaught() {
        val a = Rules.alarms(snap(liq = 100_000.0), snap(liq = 60_000.0, t = 2_000_000L), Sensitivity.NORMAL)
        assertEquals(listOf(AlarmKind.LIQUIDITY_DROP), a.map { it.kind })
    }

    @Test
    fun liquidityIsOnlyComparedWithinTheSamePool() {
        val a = Rules.alarms(snap(liq = 100_000.0, pool = "P1"), snap(liq = 10_000.0, pool = "P2"), Sensitivity.NORMAL)
        assertTrue(a.none { it.kind == AlarmKind.LIQUIDITY_DROP })
    }

    @Test
    fun sellPressureNeedsBothTradesAndWallets() {
        val manySellsFewWallets = snap(buys = 20, sells = 60, buyers = 20, sellers = 5)
        assertTrue(Rules.alarms(null, manySellsFewWallets, Sensitivity.NORMAL).none { it.kind == AlarmKind.SELL_PRESSURE })
        val broadSelling = snap(buys = 20, sells = 60, buyers = 15, sellers = 40)
        assertTrue(Rules.alarms(null, broadSelling, Sensitivity.NORMAL).any { it.kind == AlarmKind.SELL_PRESSURE })
    }

    @Test
    fun tooFewTradesIsNotPressure() {
        assertTrue(Rules.alarms(null, snap(buys = 2, sells = 9, buyers = 2, sellers = 9), Sensitivity.NORMAL).isEmpty())
    }

    @Test
    fun sharpDropAndConcentration() {
        val a = Rules.alarms(snap(top10 = 40.0), snap(c1h = -25.0, top10 = 55.0, t = 2_000_000L), Sensitivity.NORMAL)
        assertTrue(a.any { it.kind == AlarmKind.PRICE_DROP })
        assertTrue(a.any { it.kind == AlarmKind.HOLDER_CONCENTRATION })
    }

    @Test
    fun sensitiveModeLowersThresholds() {
        val prev = snap(liq = 100_000.0)
        val cur = snap(liq = 93_000.0, t = 2_000_000L)
        assertTrue(Rules.alarms(prev, cur, Sensitivity.NORMAL).isEmpty())
        assertTrue(Rules.alarms(prev, cur, Sensitivity.SENSITIVE).any { it.kind == AlarmKind.LIQUIDITY_DROP })
    }

    @Test
    fun warningsForAuthoritiesAndThinPools() {
        val w = Rules.warnings(snap(liq = 5_000.0).copy(mintAuthority = true, freezeAuthority = false))
        assertEquals(listOf("Mint authority", "Thin liquidity"), w.map { it.label })
    }
}
