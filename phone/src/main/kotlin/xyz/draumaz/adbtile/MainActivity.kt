package xyz.draumaz.adbtile

import android.Manifest
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import xyz.draumaz.adbtile.DebugSessionService.Phase

internal data class PhoneState(
    val ready: Boolean,
    val phase: Phase,
    val address: String?,
    val port: Int?,
    val seconds: Int?,
    val discoveryAllowed: Boolean,
    val discoveryAge: Long,
) {
    val endpoint: String?
        get() = if (phase == Phase.ON && address != null && port != null) "$address:$port" else null
    val looking: Boolean
        get() = phase == Phase.ON && seconds != null && discoveryAllowed && endpoint == null
    val stalled: Boolean
        get() = looking && discoveryAge >= 10_000L
}

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Adb.canWrite(this) && DebugSessionService.displayPhase(this) == Phase.OFF) {
            DebugSessionService.start(this)
        }
    }
    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun snapshot(): PhoneState {
        val phase = DebugSessionService.displayPhase(this)
        val on = phase == Phase.ON
        return PhoneState(
            Adb.canWrite(this), phase,
            if (on) Adb.wifiAddress(this) else null,
            if (on) Adb.tlsPort else null,
            if (on) DebugSessionService.idleTimer?.remainingSeconds(SystemClock.elapsedRealtime()) else null,
            Adb.canDiscover(this),
            DebugSessionService.portSearchStarted?.let { SystemClock.elapsedRealtime() - it } ?: 0L,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var state by remember { mutableStateOf(snapshot()) }
            val tiles = remember { getSharedPreferences("tiles", MODE_PRIVATE) }
            var tileAdded by remember { mutableStateOf(tiles.getBoolean("added", false)) }
            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    // A package update can leave the setting on without a running service.
                    // Resume only sessions previously started from this app.
                    val resume = DebugSessionService.phase == Phase.OFF &&
                        tiles.getBoolean("managed", false)
                    val discoveryGranted = DebugSessionService.phase == Phase.ON &&
                        DebugSessionService.portSearchStarted == null && Adb.canDiscover(this@MainActivity)
                    if ((resume || discoveryGranted) && Adb.canWrite(this@MainActivity) &&
                        Adb.isWirelessOn(this@MainActivity)
                    ) {
                        DebugSessionService.start(this@MainActivity)
                    }
                    while (true) {
                        state = snapshot()
                        tileAdded = tiles.getBoolean("added", false)
                        delay(if (state.phase == Phase.CONNECTING) 250 else 1000)
                    }
                }
            }
            PhoneScreen(
                state = state,
                grantCommand = Adb.grantCommand(this),
                tileAdded = tileAdded,
                onToggle = {
                    val start = DebugSessionService.displayPhase(this) == Phase.OFF
                    Haptics.toggle(this, start)
                    if (start) {
                        if (requestOptionalPermissions()) return@PhoneScreen
                        DebugSessionService.start(this)
                    } else DebugSessionService.stop(this)
                    state = state.copy(phase = if (start) Phase.CONNECTING else Phase.OFF)
                },
                onRetry = {
                    if (snapshot().stalled) {
                        DebugSessionService.restart(this)
                        state = state.copy(phase = Phase.CONNECTING)
                    }
                },
                onCopy = { text ->
                    getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("ADB command", text))
                },
                onAdd = { addTile { tiles.edit { putBoolean("added", true) }; tileAdded = true } },
                onSettings = { openSettings(it) },
            )
        }
    }

    private fun requestOptionalPermissions(): Boolean {
        val missing = buildList {
            if (!Adb.canDiscover(this@MainActivity)) add(Adb.LAN)
            if (!granted(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isEmpty()) return false
        permissions.launch(missing.toTypedArray())
        return true
    }

    private fun addTile(done: () -> Unit) {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, QuickSettingsService::class.java),
            getString(R.string.tile_label), Icon.createWithResource(this, R.drawable.ic_adb), mainExecutor,
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> done()
                else -> Toast.makeText(this, "You can also add Wireless ADB from Quick Settings → Edit.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openSettings(action: String) {
        val intent = Intent(action)
        if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
            intent.data = "package:$packageName".toUri()
        }
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
