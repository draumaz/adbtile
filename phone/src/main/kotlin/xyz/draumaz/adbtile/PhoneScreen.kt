package xyz.draumaz.adbtile

import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.draumaz.adbtile.DebugSessionService.Phase

private val Violet = Color(0xFFCEB7FF)
private val Mint = Color(0xFF80EBD3)
private val Ink = Color(0xFF21172F)
private val Peach = Color(0xFFFFC59E)

@Composable
private fun roundedFont() = remember {
    FontFamily(listOf(450, 650, 850).map { weight ->
        Font(R.font.google_sans_flex, weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(
                FontVariation.Setting("wght", weight.toFloat()),
                FontVariation.Setting("ROND", 100f),
                FontVariation.Setting("opsz", 34f),
            ))
    })
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneScreen(
    state: PhoneState, grantCommand: String, tileAdded: Boolean,
    onToggle: () -> Unit, onRetry: () -> Unit, onCopy: (String) -> Unit,
    onAdd: () -> Unit, onSettings: (String) -> Unit,
) {
    var help by remember { mutableStateOf(false) }
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    val palette = if (dark) darkColorScheme(
        background = Color(0xFF131116), surface = Color(0xFF201E25),
        surfaceContainer = Color(0xFF28252E), primary = Violet, onPrimary = Ink,
        onSurface = Color(0xFFF6F0FC), onSurfaceVariant = Color(0xFFCBC4D5),
    ) else lightColorScheme(
        background = Color(0xFFF6F2FC), surface = Color.White,
        surfaceContainer = Color.White, primary = Color(0xFF624299),
        onSurface = Ink, onSurfaceVariant = Color(0xFF625B6B),
    )
    MaterialExpressiveTheme(colorScheme = palette, motionScheme = MotionScheme.expressive()) {
        ProvideTextStyle(TextStyle(fontFamily = roundedFont(), fontSize = 16.sp, fontWeight = FontWeight(450))) {
            CompositionLocalProvider(LocalContentColor provides palette.onSurface) {
                Box(Modifier.fillMaxSize().background(palette.background).safeDrawingPadding(),
                    contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp).padding(top = 16.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("ADB Tile", Modifier.weight(1f), fontSize = 40.sp,
                                fontWeight = FontWeight.Black, letterSpacing = (-1.4).sp)
                            RoundIcon(Icons.AutoMirrored.Rounded.HelpOutline, "Help", palette.surfaceContainer, palette.onSurface) {
                                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                help = true
                            }
                        }
                        Hero(state, if (state.ready) onToggle else ({ onCopy(grantCommand) }))
                        if (state.ready || state.externalSession) {
                            Connection(state, onCopy, onSettings, onRetry)
                        }
                        if (!state.ready) {
                            Setup(grantCommand, onCopy, onSettings)
                        }
                        ActionRow(Icons.Rounded.GridView, Violet, "Quick Settings",
                            if (tileAdded) "Wireless ADB added" else "Add the toggle to your shade",
                            if (tileAdded) Icons.Rounded.Check else Icons.Rounded.Add, if (tileAdded) null else onAdd)
                    }
                }
                if (help) ModalBottomSheet(
                    onDismissRequest = { help = false },
                    sheetState = rememberBottomSheetState(
                        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
                    ),
                    containerColor = palette.surface,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Wireless debugging", fontSize = 28.sp, fontWeight = FontWeight.Black)
                        Text("Use a trusted Wi-Fi network. Connect your computer to the same network and approve the phone’s prompt.")
                        Text("For a new computer, open Wireless debugging in Developer options and pair using a code. Then copy the adb connect command from this app.")
                        Text("How Auto-off works", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("When you turn on wireless debugging with ADB Tile, a five-minute countdown starts. At zero, the app turns wireless debugging off.")
                        Text("Every 30 seconds, ADB Tile checks how much data your phone sent over Wi-Fi, excluding its own traffic. More than 1,024 bytes in that interval resets the timer to 5:00.")
                        Text("ADB commands and background activity like photo backups can both reset the timer. If you’re done debugging, tap Turn off to end the session right away.")
                        ActionRow(Icons.Rounded.Code, Mint, "Developer options", "Pair a computer", Icons.AutoMirrored.Rounded.OpenInNew, action = {
                            onSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun Hero(state: PhoneState, action: () -> Unit) {
    val on = state.externalSession || state.endpoint != null
    val connecting = state.ready && (state.phase == Phase.CONNECTING || state.looking && !state.stalled)
    val tint by animateColorAsState(when { on -> Mint; state.ready && state.phase != Phase.OFF -> Peach; else -> Violet })
    val pop = remember { Animatable(1f) }
    LaunchedEffect(state.phase) {
        pop.snapTo(0.82f)
        pop.animateTo(1f, spring(0.38f, 320f))
    }
    val angle = if (connecting) {
        rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing))).value
    } else 0f
    val heading = when {
        on -> "Debugging on"
        !state.ready -> "One-time setup"
        connecting -> "Connecting…"
        state.stalled -> "No ADB port"
        state.phase == Phase.ON -> "Port unknown"
        else -> "Debugging off"
    }
    val label = when {
        !state.ready -> "Copy setup command"
        connecting -> "Cancel"
        state.phase == Phase.ON -> "Turn off"
        else -> "Turn on"
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(40.dp)).background(tint).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(143.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.AutoAwesome, null, Modifier.offset(x = (-94).dp, y = (-28).dp).size(33.dp), Ink)
            Icon(Icons.Rounded.Star, null, Modifier.offset(x = 89.dp, y = 35.dp).rotate(16f).size(23.dp), Ink)
            Box(Modifier.scale(pop.value), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.scallop_filled), null, Modifier.size(142.dp).rotate(angle), Ink)
                Icon(painterResource(R.drawable.ic_adb), null, Modifier.size(82.dp), tint)
            }
        }
        Spacer(Modifier.height(8.dp))
        AnimatedContent(heading) {
            Text(it, fontSize = 34.sp, fontWeight = FontWeight.Black, color = Ink,
                letterSpacing = (-1).sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().clip(CircleShape).background(Ink)
            .clickable(role = Role.Button, onClick = action).heightIn(min = 60.dp).padding(10.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (state.ready) Icons.Rounded.PowerSettingsNew else Icons.Rounded.ContentCopy, null, tint = tint)
            Spacer(Modifier.width(10.dp))
            Text(label, color = tint, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Connection(state: PhoneState, copy: (String) -> Unit, settings: (String) -> Unit, retry: () -> Unit) {
    val on = state.phase == Phase.ON
    val endpoint = state.endpoint
    val title = when {
        endpoint != null -> endpoint
        !on -> "IP address & port"
        !state.discoveryAllowed -> "Allow local network"
        state.stalled -> "Restart debugging"
        state.address == null -> "Waiting for Wi-Fi…"
        else -> "Finding port…"
    }
    val action: (() -> Unit)? = when {
        endpoint != null -> ({ copy("adb connect $endpoint") })
        state.stalled -> retry
        on && !state.discoveryAllowed -> ({ settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) })
        else -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        ActionRow(Icons.Rounded.Wifi, Mint, title, when {
            endpoint != null -> "Copy adb connect command"
            !on -> "Available when debugging is on"
            !state.discoveryAllowed -> "Open app permissions"
            state.stalled -> "Check Wi-Fi, then tap to retry"
            else -> state.address ?: "Connect to a trusted network"
        }, when {
            endpoint != null -> Icons.Rounded.ContentCopy
            state.stalled -> Icons.Rounded.Refresh
            else -> Icons.AutoMirrored.Rounded.OpenInNew
        }, action, true)
        val seconds = if (on) state.seconds else null
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer,
            RoundedCornerShape(8.dp, 8.dp, 30.dp, 30.dp)).padding(18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Badge(Icons.Rounded.Timer, Peach)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Auto-off", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                if (seconds == null) {
                    Detail(if (on) "No active timer" else "After 5 minutes of inactivity")
                } else {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { seconds / IDLE_SECONDS.toFloat() },
                        modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                }
            }
            if (seconds != null) Text(timerDigits(seconds), Modifier.padding(start = 12.dp),
                fontWeight = FontWeight.Black, fontSize = 26.sp)
        }
    }
}

@Composable
private fun Setup(command: String, copy: (String) -> Unit, settings: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer,
        RoundedCornerShape(30.dp)).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Grant access with ADB", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Detail("Enable USB debugging, connect this phone to your computer and run this command in a terminal.")
        Text(command, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.background).clickable { copy(command) }.padding(14.dp),
            fontFamily = FontFamily.Monospace, fontSize = 14.sp)
        Row(Modifier.clip(CircleShape).clickable(role = Role.Button) {
            settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        }.heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Developer options", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.padding(start = 8.dp).size(18.dp), MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 19.sp)
}

@Composable
private fun Badge(icon: ImageVector, tint: Color) {
    Box(Modifier.size(46.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Ink)
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, bg: Color, fg: Color, action: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(bg).clickable(role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) { Icon(icon, description, tint = fg) }
}

@Composable
private fun ActionRow(icon: ImageVector, tint: Color, title: String, subtitle: String, end: ImageVector,
    action: (() -> Unit)?, grouped: Boolean = false) {
    val shape = if (grouped) RoundedCornerShape(30.dp, 30.dp, 8.dp, 8.dp) else RoundedCornerShape(30.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
        .then(if (action != null) Modifier.clickable(role = Role.Button, onClick = action) else Modifier)
        .padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(icon, tint)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Detail(subtitle)
        }
        if (action != null || end == Icons.Rounded.Check) {
            Icon(end, null, Modifier.padding(start = 8.dp), MaterialTheme.colorScheme.primary)
        }
    }
}
