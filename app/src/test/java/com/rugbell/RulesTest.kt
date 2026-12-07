package com.rugbell

import com.rugbell.data.AlarmKind
import com.rugbell.data.Rules
import com.rugbell.data.Sensitivity
import com.rugbell.data.TokenSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private fun snap(
        liq: Double? = 100_000.0, price: Double? = 0.01, buys: Int? = 50, sells: Int? = 50, buyers: Int? = 40, sellers: Int? = 40,
        c1h: Double? = 0.0, top10: Double? = 40.0, pool: String = "P1", t: Long = 1_000_000L,
        sellUsd: Double? = null, buyUsd: Double? = null, maxSell: Double? = null,
    ) = TokenSnap(
        mint = "M", symbol = "TKN", name = "Token", priceUsd = price, fdvUsd = null, volume24hUsd = null,
        poolAddress = pool, poolName = "TKN / SOL", dex = "raydium", poolCreatedAtMs = null, liquidityUsd = liq,
        change1hPct = c1h, change24hPct = null, buys1h = buys, sells1h = sells, buyers1h = buyers, sellers1h = sellers,
        sellUsd1h = sellUsd, buyUsd1h = buyUsd, maxSellUsd1h = maxSell,
        top10Pct = top10, takenAtMs = t,
    )

    private fun kinds(prev: TokenSnap?, cur: TokenSnap, s: Sensitivity = Sensitivity.NORMAL) = Rules.alarms(prev, cur, s).map { it.kind }

    @Test
    fun calmTokenRaisesNothing() {
        assertTrue(kinds(snap(), snap(t = 2_000_000L, sellUsd = 3_000.0, buyUsd = 3_500.0, maxSell = 400.0)).isEmpty())
    }

    @Test
    fun liquidityPullIsCaught() {
        assertEquals(listOf(AlarmKind.LIQUIDITY_PULLED), kinds(snap(liq = 100_000.0), snap(liq = 60_000.0, t = 2_000_000L)))
    }

    @Test
    fun priceMoveAloneIsNotAPull() {
        // price fell 36%: a constant-product pool's USD liquidity falls to sqrt(0.64) = 80% with no one removing anything
        val prev = snap(liq = 100_000.0, price = 0.01)
        val cur = snap(liq = 80_000.0, price = 0.0064, t = 2_000_000L)
        assertTrue(AlarmKind.LIQUIDITY_PULLED !in kinds(prev, cur))
        assertEquals(0.0, Rules.liquidityPulledFraction(prev, cur)!!, 1e-9)
        // the same price move with liquidity down to 50% means about 37% was pulled on top of the price effect
        val pulled = snap(liq = 50_000.0, price = 0.0064, t = 2_000_000L)
        assertTrue(AlarmKind.LIQUIDITY_PULLED in kinds(prev, pulled))
        assertEquals(0.375, Rules.liquidityPulledFraction(prev, pulled)!!, 1e-9)
    }

    @Test
    fun liquidityIsOnlyComparedWithinTheSamePool() {
        val a = kinds(snap(liq = 100_000.0, pool = "P1"), snap(liq = 10_000.0, pool = "P2"))
        assertTrue(AlarmKind.LIQUIDITY_PULLED !in a)
    }

    @Test
    fun sellPressureByCountNeedsBothTradesAndWallets() {
        val manySellsFewWallets = snap(buys = 20, sells = 60, buyers = 20, sellers = 5)
        assertTrue(AlarmKind.SELL_PRESSURE !in kinds(null, manySellsFewWallets))
        val broadSelling = snap(buys = 20, sells = 60, buyers = 15, sellers = 40)
        assertTrue(AlarmKind.SELL_PRESSURE in kinds(null, broadSelling))
    }

    @Test
    fun manySmallSellersIntoBigBuyersIsNotPressure() {
        // seen live (QST, 12/7): 132 sells vs 66 buys by count, but $8.1K sold vs $9.3K bought over the full hour
        val retailSellingIntoWhale = snap(buys = 66, sells = 132, buyers = 48, sellers = 95, sellUsd = 8_100.0, buyUsd = 9_300.0)
        assertTrue(AlarmKind.SELL_PRESSURE !in kinds(null, retailSellingIntoWhale))
        // seen live (HKR, 12/7): the same pattern over the last 49 minutes of trades still counts as net buying
        assertTrue(AlarmKind.SELL_PRESSURE !in kinds(null, retailSellingIntoWhale.copy(tradesWindowMin = 49)))
        // but a few minutes of a busy pool's trades can't overrule the hourly counts
        assertTrue(AlarmKind.SELL_PRESSURE in kinds(null, retailSellingIntoWhale.copy(tradesWindowMin = 8)))
    }

    @Test
    fun sellPressureTitleSaysWhichSideFired() {
        val byCount = Rules.alarms(null, snap(buys = 20, sells = 60, buyers = 15, sellers = 40), Sensitivity.NORMAL).single { it.kind == AlarmKind.SELL_PRESSURE }
        assertTrue(byCount.title.endsWith("sellers outnumber buyers"))
        val byValue = Rules.alarms(null, snap(buys = 50, sells = 10, buyers = 45, sellers = 3, sellUsd = 40_000.0, buyUsd = 6_000.0), Sensitivity.NORMAL).single { it.kind == AlarmKind.SELL_PRESSURE }
        assertTrue(byValue.title.endsWith("selling outweighs buying"))
    }

    @Test
    fun sellPressureByValueCatchesAFewBigSellers() {
        // trade counts look balanced, but the dollars are not
        val fewWhales = snap(buys = 50, sells = 10, buyers = 45, sellers = 3, sellUsd = 40_000.0, buyUsd = 6_000.0)
        assertTrue(AlarmKind.SELL_PRESSURE in kinds(null, fewWhales))
        val small = snap(sellUsd = 2_000.0, buyUsd = 100.0)
        assertTrue(AlarmKind.SELL_PRESSURE !in kinds(null, small))
    }

    @Test
    fun tooFewTradesIsNotPressure() {
        assertTrue(kinds(null, snap(buys = 2, sells = 9, buyers = 2, sellers = 9)).isEmpty())
    }

    @Test
    fun largeSingleSellAgainstLiquidity() {
        val a = Rules.alarms(null, snap(liq = 100_000.0, maxSell = 8_000.0), Sensitivity.NORMAL)
        val large = a.firstOrNull { it.kind == AlarmKind.LARGE_SELL }
        assertNotNull(large)
        assertTrue(large!!.detail.contains("8.0%"))
        assertTrue(AlarmKind.LARGE_SELL !in kinds(null, snap(liq = 100_000.0, maxSell = 3_000.0)))
        assertTrue(AlarmKind.LARGE_SELL in kinds(null, snap(liq = 100_000.0, maxSell = 3_000.0), Sensitivity.SENSITIVE))
    }

    @Test
    fun holderShiftIsReportedInBothDirections() {
        val up = Rules.alarms(snap(top10 = 40.0), snap(top10 = 55.0, t = 2_000_000L), Sensitivity.NORMAL).single { it.kind == AlarmKind.HOLDER_SHIFT }
        assertTrue(up.title.contains("concentrating"))
        val down = Rules.alarms(snap(top10 = 55.0), snap(top10 = 40.0, t = 2_000_000L), Sensitivity.NORMAL).single { it.kind == AlarmKind.HOLDER_SHIFT }
        assertTrue(down.title.contains("exiting"))
    }

    @Test
    fun sharpDrop() {
        assertTrue(AlarmKind.PRICE_DROP in kinds(snap(), snap(c1h = -25.0, t = 2_000_000L)))
        assertTrue(AlarmKind.PRICE_DROP !in kinds(snap(), snap(c1h = -8.0, t = 2_000_000L)))
    }

    @Test
    fun sensitiveModeLowersThresholds() {
        val prev = snap(liq = 100_000.0)
        val cur = snap(liq = 93_000.0, t = 2_000_000L)
        assertTrue(kinds(prev, cur).isEmpty())
        assertTrue(AlarmKind.LIQUIDITY_PULLED in kinds(prev, cur, Sensitivity.SENSITIVE))
    }

    @Test
    fun tinyPricesHaveNoExponent() {
        assertEquals("$0.00001543", Rules.price(1.543e-5))
        assertEquals("$0.002876", Rules.price(0.002876))
        assertEquals("$1.2500", Rules.price(1.25))
    }

    @Test
    fun shortTradeWindowIsSaid() {
        val busy = snap(sells = 60, buys = 20, buyers = 15, sellers = 40, sellUsd = 9_000.0, buyUsd = 1_000.0).copy(tradesWindowMin = 24)
        val a = Rules.alarms(null, busy, Sensitivity.NORMAL).single { it.kind == AlarmKind.SELL_PRESSURE }
        assertTrue(a.detail.contains("last 24 min of trades"))
        assertEquals("last 24 min", Rules.tradesSpan(busy))
        assertEquals("1h", Rules.tradesSpan(snap()))
    }

    @Test
    fun warningsForAuthoritiesAndThinPools() {
        val w = Rules.warnings(snap(liq = 5_000.0).copy(mintAuthority = true, freezeAuthority = false))
        assertEquals(listOf("Mint authority", "Thin liquidity"), w.map { it.label })
    }
}
