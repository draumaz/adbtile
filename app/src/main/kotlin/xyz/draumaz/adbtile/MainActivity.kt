package xyz.draumaz.adbtile

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import xyz.draumaz.adbtile.DebugSessionService.Phase

/** Android 17's local network permission; not in this SDK's Manifest.permission yet. */
private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** Setup and status. Day to day, the tile does everything. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The "debugging is on" reminder is a notification, and finding adbd's port is a
        // local-network lookup. Ask for both once.
        val wanted = listOf(Manifest.permission.POST_NOTIFICATIONS, ACCESS_LOCAL_NETWORK)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
        setContent {
            MaterialTheme {
                AppScaffold { StatusScreen() }
            }
        }
    }
}

@Composable
private fun StatusScreen() {
    val ctx = LocalContext.current
    var ready by remember { mutableStateOf(Adb.canWrite(ctx)) }
    var phase by remember { mutableStateOf(DebugSessionService.displayPhase(ctx)) }
    var remaining by remember { mutableStateOf<Int?>(null) }
    var endpoint by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ready = Adb.canWrite(ctx) }
    // Poll while open: the state changes from the service and from Settings.
    LaunchedEffect(Unit) {
        while (true) {
            phase = DebugSessionService.displayPhase(ctx)
            endpoint = if (phase == Phase.ON) Adb.endpoint(ctx) else null
            remaining = DebugSessionService.idleTimer?.remainingSeconds(SystemClock.elapsedRealtime())
            delay(1_000)
        }
    }

    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { padding ->
        ScalingLazyColumn(state = listState, contentPadding = padding) {
            item { ListHeader { Text("Wireless debugging") } }

            if (!ready) {
                item {
                    Text(
                        "One-time setup. With the watch connected to adb, run:",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                item {
                    Text(
                        Adb.grantCommand(ctx),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyExtraSmall,
                    )
                }
                item {
                    Text(
                        "Then add the Wireless debugging tile.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                return@ScalingLazyColumn
            }

            item {
                Text(
                    when (phase) {
                        Phase.ON -> "On" + (endpoint?.let { " at $it" } ?: "")
                        Phase.CONNECTING -> "Connecting to Wi-Fi…"
                        Phase.OFF -> "Off. Wi-Fi stays off for adb."
                    },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (phase == Phase.ON && remaining != null) {
                item {
                    remaining?.let {
                        Text(autoOffLabel(it), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
                item {
                    Text(
                        "Turns off automatically after 5 minutes with no ADB activity.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item {
                if (phase == Phase.OFF) {
                    Button(
                        onClick = { DebugSessionService.start(ctx); phase = Phase.CONNECTING },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Turn on") },
                    )
                } else {
                    FilledTonalButton(
                        onClick = { DebugSessionService.stop(ctx); phase = Phase.OFF },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Turn off") },
                    )
                }
            }
        }
    }
}
