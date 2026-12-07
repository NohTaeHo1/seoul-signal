package com.rugbell.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.rugbell.MainActivity
import com.rugbell.data.Alarm
import com.rugbell.data.AlarmKind
import com.rugbell.data.Rules
import com.rugbell.data.Store
import com.rugbell.data.TokenSnap

/** Home-screen widget: the watched tokens that need attention first, refreshed after every check. */
class RugbellWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = Store(context)
        val now = System.currentTimeMillis()
        // the most serious alarm per token in the last 6 hours: its kind is the reason shown on the row
        val recentAlarms = store.alarms.filter { now - it.atMs < 6 * 60 * 60 * 1000 }.groupBy { it.mint }
            .mapValues { (_, list) -> list.minWith(compareBy<Alarm> { SEVERITY.indexOf(it.kind) }.thenByDescending { it.atMs }) }
        val rows = store.watchlist.mapNotNull { store.snapshot(it) }
            .map { Row3(it, status(it, recentAlarms[it.mint])) }
            .sortedBy { it.status.rank }
            .take(5)
        val last = store.lastCheckMs
        provideContent { Content(rows, store.watchlist.size, if (last > 0) "checked ${Rules.ago(now - last)} ago" else "not checked yet") }
    }

    private data class Status(val label: String, val color: Color, val rank: Int, val reason: String?)
    private data class Row3(val t: TokenSnap, val status: Status)

    private fun status(t: TokenSnap, alarm: Alarm?): Status {
        val warnings = Rules.warnings(t)
        return when {
            alarm != null -> Status("ALARM", Color(0xFFFF5D5D), 0, reason(alarm.kind))
            warnings.isNotEmpty() -> Status("WATCH", Color(0xFFFFB547), 1, warnings.first().label.lowercase())
            else -> Status("OK", Color(0xFF4CD6A1), 2, null)
        }
    }

    private fun reason(k: AlarmKind) = when (k) {
        AlarmKind.LIQUIDITY_PULLED -> "liquidity pulled"
        AlarmKind.SELL_PRESSURE -> "sell pressure"
        AlarmKind.LARGE_SELL -> "large sell"
        AlarmKind.PRICE_DROP -> "sharp drop"
        AlarmKind.HOLDER_SHIFT -> "holder shift"
    }

    @Composable
    private fun Content(rows: List<Row3>, count: Int, checked: String) {
        val text = ColorProvider(Color(0xFFE8EDF5))
        val muted = ColorProvider(Color(0xFF9AA4B2))
        Column(
            modifier = GlanceModifier.fillMaxSize().background(Color(0xFF171B22)).cornerRadius(16.dp).padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rugbell", style = TextStyle(color = ColorProvider(Color(0xFFFFB547)), fontWeight = FontWeight.Bold, fontSize = 14.sp))
                Spacer(GlanceModifier.width(8.dp))
                Text("$count watched · $checked", style = TextStyle(color = muted, fontSize = 11.sp))
            }
            Spacer(GlanceModifier.height(6.dp))
            if (rows.isEmpty()) {
                Text("Open Rugbell to add tokens.", style = TextStyle(color = muted, fontSize = 12.sp))
            }
            rows.forEach { r ->
                Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.status.label, style = TextStyle(color = ColorProvider(r.status.color), fontWeight = FontWeight.Bold, fontSize = 11.sp))
                    Spacer(GlanceModifier.width(8.dp))
                    Text(r.t.symbol, style = TextStyle(color = text, fontWeight = FontWeight.Medium, fontSize = 13.sp))
                    Spacer(GlanceModifier.width(8.dp))
                    r.status.reason?.let {
                        Text(it, style = TextStyle(color = ColorProvider(r.status.color), fontSize = 11.sp))
                        Spacer(GlanceModifier.width(6.dp))
                    }
                    Text("1h " + Rules.signedPct(r.t.change1hPct) + " · liq " + Rules.usd(r.t.liquidityUsd), style = TextStyle(color = muted, fontSize = 11.sp), maxLines = 1)
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            Text("Data provided by CoinGecko", style = TextStyle(color = muted, fontSize = 9.sp))
        }
    }

    companion object {
        /** Most serious first: an emptied pool or a crash matters more than one big sell or a lopsided hour. */
        private val SEVERITY = listOf(AlarmKind.LIQUIDITY_PULLED, AlarmKind.PRICE_DROP, AlarmKind.LARGE_SELL, AlarmKind.SELL_PRESSURE, AlarmKind.HOLDER_SHIFT)

        suspend fun refresh(context: Context) {
            runCatching { RugbellWidget().updateAll(context) }
        }

        /** Asks the launcher to pin the widget (Android 8+); the launcher shows its own confirmation. */
        fun requestPin(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            val mgr = context.getSystemService(AppWidgetManager::class.java) ?: return false
            if (!mgr.isRequestPinAppWidgetSupported) return false
            return mgr.requestPinAppWidget(ComponentName(context, RugbellWidgetReceiver::class.java), null, null)
        }
    }
}

class RugbellWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RugbellWidget()
}
