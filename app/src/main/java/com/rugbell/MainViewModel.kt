package com.rugbell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.rugbell.data.Alarm
import com.rugbell.data.Api
import com.rugbell.data.Checker
import com.rugbell.data.Sensitivity
import com.rugbell.data.Store
import com.rugbell.data.TokenSnap
import com.rugbell.work.Alarms
import com.funkatronics.encoders.Base58
import com.solanamobile.seekerconnect.DappIdentity
import com.solanamobile.seekerconnect.SeekerConnect
import com.solanamobile.seekerconnect.SeekerConnectConfig
import com.solanamobile.seekerconnect.SeekerConnectException
import com.solanamobile.seekerconnect.android.MwaSeekerLink
import com.solanamobile.seekerconnect.android.SharedPreferencesAuthorizationCache
import com.solanamobile.seekerconnect.compose.SeekerConnectDialogState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant

data class UiState(
    val address: String? = null,
    val verified: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val tokens: List<TokenSnap> = emptyList(),
    val pending: List<String> = emptyList(),
    val alarms: List<Alarm> = emptyList(),
    val lastCheckMs: Long = 0,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    val focusMint: String? = null,
    /** Seeker Genesis Token mint held by the verified wallet, if any. */
    val sgt: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val dialogs = SeekerConnectDialogState()
    private val store = Store(application)
    private val api = Api(BuildConfig.PROXY_URL)
    private val checker = Checker(api, store)

    private val seekerConnect = SeekerConnect(
        SeekerConnectConfig(
            identity = DappIdentity("Rugbell", "https://rugbell.app", "favicon.ico"),
            chain = "solana:mainnet",
        ),
        MwaSeekerLink(application),
        SharedPreferencesAuthorizationCache(application),
        dialogs,
    )

    private val _ui = MutableStateFlow(UiState(sensitivity = store.sensitivity, lastCheckMs = store.lastCheckMs, alarms = store.alarms.reversed(), sgt = store.seekerGenesis))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        seekerConnect.authorization
            .onEach { auth ->
                val addr = auth?.accounts?.firstOrNull()?.address
                _ui.update { it.copy(address = addr, verified = addr != null && store.verifiedWallet == addr) }
            }
            .launchIn(viewModelScope)
        viewModelScope.launch { runCatching { seekerConnect.restore() } }
        loadCached()
    }

    private fun loadCached() {
        val snaps = store.watchlist.mapNotNull { store.snapshot(it) }
        _ui.update { it.copy(tokens = sortByRisk(snaps), pending = store.watchlist - snaps.map { s -> s.mint }.toSet()) }
    }

    fun connect(host: ComponentActivity) = host.lifecycleScope.launch {
        perform { seekerConnect.connect(host); null }
    }

    /** Sign in with Solana style message: proves the wallet is yours before its holdings are watched. */
    fun verifyAndImport(host: ComponentActivity) = host.lifecycleScope.launch {
        perform {
            val address = checkNotNull(_ui.value.address)
            val msg = "Rugbell wants you to sign in with your Solana account:\n$address\n\n" +
                "Watch my token holdings and alert me about liquidity pulls, sell pressure and sharp drops.\n\n" +
                "Issued At: ${Instant.now()}"
            val sig = seekerConnect.signMessages(host, listOf(address), listOf(msg.encodeToByteArray())).single()
            store.verifiedWallet = address
            _ui.update { it.copy(verified = true) }
            val signed = "Signed (${Base58.encodeToString(sig).take(8)}…)."
            // Seeker Genesis Token: checked onchain by the proxy (Token-2022 group membership), shown as a badge
            val sgt = runCatching { api.seekerGenesis(address).firstOrNull() }.getOrNull()
            store.seekerGenesis = sgt
            _ui.update { it.copy(sgt = sgt) }
            val mints = try {
                api.holdings(address)
            } catch (e: Exception) {
                return@perform "$signed Could not read balances: ${e.message}"
            }
            val added = store.add(mints)
            checkNow()
            "$signed Found ${mints.size} tokens in this wallet, $added new on your watchlist." +
                (if (mints.isEmpty()) " Nothing to watch yet: try today's trending tokens below." else "")
        }
    }

    /** For an empty wallet (or a judge's test wallet): watch today's trending Solana tokens on CoinGecko, plus SKR. */
    fun starter() = viewModelScope.launch {
        perform {
            val trending = api.trending().take(5)
            val added = store.add(trending + Api.SKR)
            checkNow()
            "Watching $added tokens: today's top trending Solana pools on CoinGecko, plus SKR."
        }
    }

    fun disconnect() = viewModelScope.launch {
        perform {
            seekerConnect.disconnect(); store.verifiedWallet = null; store.seekerGenesis = null
            _ui.update { it.copy(sgt = null) }
            null
        }
    }

    /** Text from the share sheet or the paste box: mints are added directly, DEX pool links are resolved to their token. */
    fun addFromText(text: String) = viewModelScope.launch {
        perform {
            val found = Api.addressesIn(text)
            if (found.isEmpty()) return@perform "No Solana address found in that text."
            val asTokens = api.tokens(found).keys
            val rest = found - asTokens
            val fromPools = if (rest.isNotEmpty()) runCatching { api.poolBaseMints(rest) }.getOrDefault(emptyList()) else emptyList()
            val mints = (asTokens + fromPools).distinct()
            if (mints.isEmpty()) return@perform "CoinGecko has no Solana token or pool for that address."
            val before = store.watchlist.toSet()
            store.add(mints)
            checkNow()
            val fresh = mints.filter { it !in before }
            val names = fresh.map { m -> store.snapshot(m)?.symbol ?: (m.take(4) + "…") }
            if (fresh.isEmpty()) "Already watching that token." else "Found in the text: ${names.joinToString(", ")}. Now watching."
        }
    }

    fun remove(mint: String) {
        store.remove(mint)
        loadCached()
    }

    fun setSensitivity(s: Sensitivity) {
        store.sensitivity = s
        _ui.update { it.copy(sensitivity = s) }
    }

    fun focus(mint: String?) = _ui.update { it.copy(focusMint = mint) }

    fun refresh() = viewModelScope.launch { perform { checkNow(); null } }

    fun pinWidget() {
        val ok = com.rugbell.widget.RugbellWidget.requestPin(getApplication())
        _ui.update { it.copy(message = if (ok) "Confirm on the home screen prompt to add the widget." else "Long-press your home screen > Widgets > Rugbell.") }
    }

    private suspend fun checkNow() {
        val r = checker.run()
        Alarms.postAll(getApplication(), r.newAlarms)
        com.rugbell.widget.RugbellWidget.refresh(getApplication())
        val snaps = store.watchlist.mapNotNull { r.snaps[it] ?: store.snapshot(it) }
        _ui.update {
            it.copy(
                tokens = sortByRisk(snaps),
                pending = store.watchlist - snaps.map { s -> s.mint }.toSet(),
                alarms = store.alarms.reversed(),
                lastCheckMs = store.lastCheckMs,
                message = r.error?.let { e -> "Could not refresh: $e" } ?: it.message,
            )
        }
    }

    private fun sortByRisk(list: List<TokenSnap>): List<TokenSnap> {
        val recent = store.alarms.filter { System.currentTimeMillis() - it.atMs < 6 * 60 * 60 * 1000 }.map { it.mint }.toSet()
        return list.sortedWith(compareByDescending<TokenSnap> { it.mint in recent }.thenByDescending { com.rugbell.data.Rules.warnings(it).size }.thenBy { it.symbol })
    }

    private suspend fun perform(action: suspend () -> String?) {
        _ui.update { it.copy(busy = true, message = null) }
        try {
            val m = action()
            _ui.update { it.copy(message = m) }
        } catch (e: SeekerConnectException) {
            _ui.update { it.copy(message = "Wallet: ${e.code}") }
        } catch (e: Exception) {
            _ui.update { it.copy(message = e.message ?: "Something went wrong") }
        } finally {
            _ui.update { it.copy(busy = false) }
        }
    }
}
