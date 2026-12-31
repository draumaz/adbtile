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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import xyz.draumaz.adbtile.DebugSessionService.Phase

/** Setup and status. Day to day, the tile does everything. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The "debugging is on" reminder is a notification, and finding adbd's port is a
        // local-network lookup. Ask for both once.
        val wanted = listOfNotNull(
            Manifest.permission.POST_NOTIFICATIONS,
            Adb.LAN.takeIf { !Adb.canDiscover(this) },
        )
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

    val owner = LocalLifecycleOwner.current
    val observation = remember(ctx) { SessionObservation(ctx) }
    var usageAccess by remember { mutableStateOf(false) }
    LaunchedEffect(owner, observation) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            observation.monitor {
                ready = Adb.canWrite(ctx)
                usageAccess = hasUsageAccess(ctx)
                phase = observation.phase
                endpoint = if (phase == Phase.ON) Adb.wifiAddress(ctx)?.let { ip ->
                    observation.port?.let { "$ip:$it" } ?: ip
                } else null
                remaining = DebugSessionService.idleTimer?.remainingSeconds(SystemClock.elapsedRealtime())
            }
        }
    }

    val listState = rememberScalingLazyListState(
        initialCenterItemIndex = 2,
        initialCenterItemScrollOffset = with(LocalDensity.current) { -10.dp.roundToPx() },
    )
    ScreenScaffold(scrollState = listState) { padding ->
        ScalingLazyColumn(modifier = Modifier.fillMaxWidth(), state = listState, contentPadding = padding) {
            item { ListHeader { Text("Wireless ADB") } }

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
                        Phase.OFF -> "Off"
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
            }
            item {
                if (phase == Phase.OFF) {
                    Button(
                        onClick = { DebugSessionService.start(ctx); phase = Phase.CONNECTING },
                        modifier = Modifier.fillMaxWidth(0.78f),
                        label = { Text("Turn on", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    )
                } else {
                    FilledTonalButton(
                        onClick = { observation.forget(); DebugSessionService.stop(ctx); phase = Phase.OFF },
                        modifier = Modifier.fillMaxWidth(0.78f),
                        label = { Text(if (phase == Phase.CONNECTING) "Cancel" else "Turn off",
                            Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    )
                }
            }
            if (phase == Phase.ON && remaining != null) {
                item {
                    Text(
                        if (usageAccess) "ADB activity restarts the timer."
                        else "Fixed 5-minute limit. Allow usage access to extend it with ADB activity.",
                        modifier = Modifier.fillMaxWidth(0.8f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
