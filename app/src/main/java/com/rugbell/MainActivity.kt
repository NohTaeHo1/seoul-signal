package com.rugbell

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rugbell.data.Alarm
import com.rugbell.data.Rules
import com.rugbell.data.Sensitivity
import com.rugbell.data.TokenSnap
import com.rugbell.ui.theme.RugbellColors
import com.rugbell.ui.theme.RugbellTheme
import com.rugbell.work.Alarms
import com.rugbell.work.WatchWorker
import com.solanamobile.seekerconnect.compose.SeekerConnectButton
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogs

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the app is always dark, so system bar icons must be light whatever the system theme is
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        Alarms.ensureChannel(this)
        WatchWorker.schedule(this)
        handleIntent(intent)
        setContent {
            RugbellTheme {
                val state by vm.ui.collectAsStateWithLifecycle()
                val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33 && !Alarms.canPost(this@MainActivity)) {
                        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                Scaffold(
                    modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true },
                    containerColor = MaterialTheme.colorScheme.background,
                ) { pad ->
                    Home(
                        state = state,
                        onConnect = { vm.connect(this) },
                        onVerify = { vm.verifyAndImport(this) },
                        onDisconnect = { vm.disconnect() },
                        onAdd = { vm.addFromText(it) },
                        onRefresh = { vm.refresh() },
                        onSensitivity = { vm.setSensitivity(it) },
                        onOpen = { vm.focus(it) },
                        onRemove = { vm.remove(it) },
                        onPinWidget = { vm.pinWidget() },
                        onStarter = { vm.starter() },
                        modifier = Modifier.padding(pad),
                    )
                    state.focusMint?.let { m ->
                        state.tokens.firstOrNull { it.mint == m }?.let { t -> Detail(t, state.alarms.filter { it.mint == m }) { vm.focus(null) } }
                    }
                }
                SeekerConnectDialogs(vm.dialogs)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Share sheet ("Share > Rugbell" from X, Telegram, a DEX page) and taps on alarm notifications. */
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND && i.type?.startsWith("text/") == true) {
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.addFromText(it) }
        }
        i.getStringExtra(Alarms.EXTRA_MINT)?.let { vm.focus(it) }
    }
}

@Composable
fun Home(
    state: UiState,
    onConnect: () -> Unit,
    onVerify: () -> Unit,
    onDisconnect: () -> Unit,
    onAdd: (String) -> Unit,
    onRefresh: () -> Unit,
    onSensitivity: (Sensitivity) -> Unit,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    onPinWidget: () -> Unit,
    onStarter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var paste by remember { mutableStateOf("") }
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(RugbellColors.alarm, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text("Rugbell", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            Text(
                "Wakes you up when a Solana token you hold starts to rug: liquidity pulled, sellers piling in, sharp drops.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        }
        item { WalletCard(state, onConnect, onVerify, onDisconnect) }
        state.message?.let { m ->
            item {
                Text(m, Modifier.fillMaxWidth().testTag("message").background(RugbellColors.accent.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        // what matters first: is anything wrong with what I hold?
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Watching ${state.tokens.size + state.pending.size}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(if (state.lastCheckMs > 0) "checked ${Rules.ago(System.currentTimeMillis() - state.lastCheckMs)} ago" else "not checked yet",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onRefresh, enabled = !state.busy, modifier = Modifier.testTag("refresh")) { Text("Check now") }
            }
        }
        if (state.tokens.isEmpty() && state.pending.isEmpty()) {
            item {
                Text("Nothing watched yet. Connect a wallet to import what you hold, share a token to Rugbell, or start with today's trending tokens.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onStarter, enabled = !state.busy, modifier = Modifier.padding(top = 6.dp).testTag("starter")) {
                    Text("Try it with today's trending Solana tokens + SKR")
                }
            }
        }
        val recent = state.alarms.filter { System.currentTimeMillis() - it.atMs < 24 * 60 * 60 * 1000 }
        if (recent.isNotEmpty()) {
            item { Text("Alarms in the last 24 hours", fontWeight = FontWeight.SemiBold) }
            items(recent.take(3), key = { "a" + it.mint + it.kind + it.atMs }) { a -> AlarmRow(a) { onOpen(a.mint) } }
            if (recent.size > 3) item { Text("+${recent.size - 3} more on the token cards below", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(state.tokens, key = { it.mint }) { t -> TokenCard(t, state.alarms.any { it.mint == t.mint && System.currentTimeMillis() - it.atMs < 6 * 3600_000 }, { onOpen(t.mint) }, { onRemove(t.mint) }) }
        item {
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add a token", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Share a post, contract address or DEX link to Rugbell from any app, or paste a mint address.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = paste, onValueChange = { paste = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("paste"), placeholder = { Text("Mint address or link") },
                    )
                    Button(onClick = { onAdd(paste); paste = "" }, enabled = paste.isNotBlank() && !state.busy, modifier = Modifier.testTag("add")) { Text("Watch") }
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Alarm sensitivity", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Sensitivity.entries.forEach { s ->
                            FilterChip(selected = state.sensitivity == s, onClick = { onSensitivity(s) }, label = { Text(s.label) }, modifier = Modifier.testTag("sens_" + s.name))
                        }
                    }
                    Text(thresholdText(state.sensitivity), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Checks every 15 minutes in the background, even when the app is closed. The same alarm repeats at most every 2 hours.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onPinWidget, modifier = Modifier.testTag("pin_widget")) { Text("Add the widget to your home screen") }
                }
            }
        }
        item {
            HorizontalDivider()
            Text("Data provided by CoinGecko", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
        }
    }
}

private fun thresholdText(s: Sensitivity) =
    "Alarm when: ${s.liquidityPulledPct.toInt()}% of the main pool's liquidity leaves beyond what the price move explains; " +
        "selling outweighs buying in an hour (${s.sellRatio}x by trades, min ${s.minTrades1h}, or ${s.sellUsdRatio}x by dollars, min ${Rules.usd(s.minSellUsd1h)} sold); " +
        "one sell reaches ${s.largeSellPctOfLiquidity.toInt()}% of pool liquidity (min ${Rules.usd(s.minLargeSellUsd)}); " +
        "price falls ${(-s.priceDrop1hPct).toInt()}% in an hour; or the top 10 wallets' share moves ${s.holderShiftPts.toInt()} points."

@Composable
private fun WalletCard(state: UiState, onConnect: () -> Unit, onVerify: () -> Unit, onDisconnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.address == null) {
                Text("Watch what you hold", fontWeight = FontWeight.SemiBold)
                Text("Connect your wallet, then sign one message to prove it is yours. Rugbell reads your token balances; it never moves funds.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SeekerConnectButton(onClick = onConnect, enabled = !state.busy)
            } else {
                Text("Wallet ${state.address.take(4)}…${state.address.takeLast(4)}", fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("wallet"))
                if (!state.verified) {
                    Text("Sign a message to prove ownership and import your tokens.", style = MaterialTheme.typography.bodySmall)
                }
                if (state.verified) {
                    Text("Verified by signature.", style = MaterialTheme.typography.bodySmall, color = RugbellColors.ok)
                    if (state.sgt != null) {
                        Text("Seeker Genesis Token holder · verified onchain", color = RugbellColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("sgt").background(RugbellColors.accent.copy(alpha = 0.15f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.verified) {
                        Button(onClick = onVerify, enabled = !state.busy, modifier = Modifier.testTag("verify")) { Text("Sign in & import tokens") }
                    } else {
                        OutlinedButton(onClick = onVerify, enabled = !state.busy) { Text("Re-import holdings") }
                    }
                    TextButton(onClick = onDisconnect, enabled = !state.busy) { Text("Disconnect") }
                }
            }
        }
    }
}

@Composable
private fun AlarmRow(a: Alarm, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = RugbellColors.alarm.copy(alpha = 0.14f)),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(a.title, fontWeight = FontWeight.SemiBold)
            Text(a.detail, style = MaterialTheme.typography.bodySmall)
            Text("${Rules.ago(System.currentTimeMillis() - a.atMs)} ago", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TokenCard(t: TokenSnap, alarmed: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    val warnings = Rules.warnings(t)
    val status = when {
        alarmed -> "ALARM" to RugbellColors.alarm
        warnings.isNotEmpty() -> "WATCH" to RugbellColors.watch
        else -> "OK" to RugbellColors.ok
    }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).testTag("token_" + t.symbol),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
                    Text(t.symbol.take(1).uppercase(), fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.symbol, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!t.name.equals(t.symbol, ignoreCase = true)) {
                        Text(t.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(Rules.price(t.priceUsd), fontWeight = FontWeight.SemiBold)
                    Text("1h " + Rules.signedPct(t.change1hPct), style = MaterialTheme.typography.labelSmall,
                        color = if ((t.change1hPct ?: 0.0) < 0) RugbellColors.down else RugbellColors.up)
                }
                Spacer(Modifier.width(10.dp))
                Text(status.first, color = status.second, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(status.second.copy(alpha = 0.15f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Metric("Liquidity", Rules.usd(t.liquidityUsd))
                Metric("Sold / bought " + Rules.tradesSpan(t), if (t.sellUsd1h != null && t.buyUsd1h != null) "${Rules.usd(t.sellUsd1h)} / ${Rules.usd(t.buyUsd1h)}" else "n/a")
                Metric("Largest sell", t.maxSellUsd1h?.takeIf { it > 0 }?.let { Rules.usd(it) } ?: "none")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Metric("Sells / buys 1h", if (t.sells1h != null && t.buys1h != null) "${t.sells1h} / ${t.buys1h}" else "n/a")
                Metric("Top 10 hold", t.top10Pct?.let { Rules.pct(it) } ?: "n/a")
            }
            warnings.forEach { w -> Text("• ${w.label}: ${w.detail}", style = MaterialTheme.typography.bodySmall, color = RugbellColors.watch) }
            Row {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onRemove) { Text("Stop watching", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Detail(t: TokenSnap, alarms: List<Alarm>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        title = { Text(if (t.name.equals(t.symbol, ignoreCase = true)) t.symbol else "${t.symbol} · ${t.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Line("Price", Rules.price(t.priceUsd))
                Line("Change 1h / 24h", Rules.signedPct(t.change1hPct) + " / " + Rules.signedPct(t.change24hPct))
                Line("Main pool", (t.poolName ?: "n/a") + (t.dex?.let { " ($it)" } ?: ""))
                Line("Pool liquidity", Rules.usd(t.liquidityUsd))
                Line("Pool age", t.poolCreatedAtMs?.let { Rules.ago(System.currentTimeMillis() - it) } ?: "n/a")
                Line("Trades 1h", "${t.sells1h ?: "?"} sells / ${t.buys1h ?: "?"} buys")
                Line("Wallets 1h", "${t.sellers1h ?: "?"} sellers / ${t.buyers1h ?: "?"} buyers")
                Line("Sold / bought " + Rules.tradesSpan(t), "${Rules.usd(t.sellUsd1h)} / ${Rules.usd(t.buyUsd1h)}")
                Line("Largest sell " + Rules.tradesSpan(t), Rules.usd(t.maxSellUsd1h))
                Line("Holders", t.holders?.let { String.format(java.util.Locale.US, "%,d", it) } ?: "n/a")
                Line("Top 10 hold", t.top10Pct?.let { Rules.pct(it) } ?: "n/a")
                Line("Mint authority", when (t.mintAuthority) { true -> "yes"; false -> "no"; null -> "n/a" })
                Line("Freeze authority", when (t.freezeAuthority) { true -> "yes"; false -> "no"; null -> "n/a" })
                Line("24h volume", Rules.usd(t.volume24hUsd))
                Line("FDV", Rules.usd(t.fdvUsd))
                if (alarms.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Alarms", fontWeight = FontWeight.SemiBold)
                    alarms.take(5).forEach { Text("• ${it.title} (${Rules.ago(System.currentTimeMillis() - it.atMs)} ago)", style = MaterialTheme.typography.bodySmall) }
                }
                Spacer(Modifier.height(6.dp))
                val ctx = LocalContext.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Mint ${t.mint.take(6)}…${t.mint.takeLast(6)}", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("mint", t.mint))
                    }) { Text("Copy mint", style = MaterialTheme.typography.labelSmall) }
                }
                Text("Data provided by CoinGecko", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun Line(k: String, v: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(v, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
