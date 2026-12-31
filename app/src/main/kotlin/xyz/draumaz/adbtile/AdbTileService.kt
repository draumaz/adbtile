package xyz.draumaz.adbtile

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.os.SystemClock
import java.time.Instant
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.TypeBuilders
import androidx.wear.protolayout.expression.AnimationParameterBuilders
import androidx.wear.protolayout.expression.DynamicBuilders
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInt32
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import xyz.draumaz.adbtile.DebugSessionService.Phase

/** A single toggle with a live readout of the managed wireless debugging session. */
class AdbTileService : TileService() {

    private val main = Handler(Looper.getMainLooper())

    private val settingsObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            Adb.forgetWifiAddress()
            Adb.refreshTile(this@AdbTileService)
        }
    }

    override fun onCreate() {
        super.onCreate()
        contentResolver.registerContentObserver(Adb.wirelessUri, false, settingsObserver)
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(settingsObserver)
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTileEnterEvent(event: EventBuilders.TileEnterEvent) = refreshOnEnter()

    override fun onRecentInteractionEventsAsync(
        events: List<EventBuilders.TileInteractionEvent>,
    ): ListenableFuture<Void> {
        if (events.lastOrNull()?.eventType == EventBuilders.TileInteractionEvent.ENTER) refreshOnEnter()
        return super.onRecentInteractionEventsAsync(events)
    }

    private fun refreshOnEnter() {
        Adb.forgetWifiAddress()
        DebugSessionService.resumeIfNeeded(this)
        // A delivered layout is not proof that Wear OS replaced its cached frame.
        lastSignature = null
        Adb.refreshTile(this)
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            // A cached face may predate a change in Developer options.
            val current = DebugSessionService.displayPhase(this)
            val command = TileCommand.requested(requestParams.currentState.lastClickableId, current)
                ?.takeIf { Adb.canWrite(this) }
            val tapped = command != null
            val turningOn = command == TileCommand.START
            if (tapped) Haptics.toggle(this, turningOn)

            // Draw where it's going right away; the service only redraws when it gets there.
            val phase = when {
                !tapped -> current
                turningOn -> Phase.CONNECTING
                else -> Phase.OFF
            }

            val previous = lastPhase
            val motion = when {
                tapped && turningOn -> Motion.TAPPED_ON
                tapped -> Motion.TAPPED_OFF
                previous == Phase.CONNECTING && phase == Phase.ON -> Motion.ARRIVED
                else -> Motion.NONE
            }

            if (turningOn) connectingUntil = SystemClock.elapsedRealtime() + MOVE_MS
            val device = requestParams.deviceConfiguration
            val root = materialScope(this, device, allowDynamicTheme = true, defaultColorScheme = FALLBACK) {
                layout(phase, motion, minOf(device.screenWidthDp, device.screenHeightDp).toFloat())
            }
            val validity = tileValidityMs(phase, SystemClock.elapsedRealtime(),
                DebugSessionService.connectDeadline, DebugSessionService.idleTimer?.deadlineElapsed)
            val timeline = if (validity == null) TimelineBuilders.Timeline.fromLayoutElement(root)
                else boundedTimeline(root, validity)
            val rendered = signature(this, phase)
            val delivered = completer.set(
                TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    // The service redraws the tile when the state changes; this is a backstop.
                    .setFreshnessIntervalMillis(if (phase == Phase.OFF) 5 * 60_000L else 60_000L)
                    .setTileTimeline(timeline)
                    .build(),
            )
            if (delivered) {
                lastPhase = phase
                lastSignature = rendered
            }
            // Start or stop only once the new layout is on its way, so the animation isn't held up.
            if (tapped) main.post {
                toggle(turningOn)
                // Even a refused foreground start may never produce a service callback.
                main.postDelayed({
                    if (lastSignature == rendered && !turningOn) lastSignature = null
                    Adb.refreshTile(applicationContext)
                }, 1_500L)
            } else main.post {
                if (current == Phase.ON) DebugSessionService.resumeIfNeeded(this)
                Haptics.warmUp(this)
            }
            "AdbTileService.onTileRequest"
        }

    /** A cached animation must expire even if the service process dies before posting a redraw. */
    private fun boundedTimeline(root: LayoutElementBuilders.LayoutElement, duration: Long): TimelineBuilders.Timeline {
        val refresh = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(
                ModifiersBuilders.Clickable.Builder().setId("refresh")
                    .setOnClick(ActionBuilders.LoadAction.Builder().build()).build(),
            ).build())
            .addContent(label("Tap to refresh", 18f, FALLBACK.onSurface, 160f))
            .build()
        val now = System.currentTimeMillis()
        val timeline = TimelineBuilders.Timeline.Builder()
        if (duration > 0) {
            timeline.addTimelineEntry(TimelineBuilders.TimelineEntry.Builder()
                .setValidity(TimelineBuilders.TimeInterval.Builder()
                    .setStartMillis(now).setEndMillis(now + duration).build())
                .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build()).build())
        }
        return timeline.addTimelineEntry(TimelineBuilders.TimelineEntry.Builder()
            .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(refresh).build()).build()).build()
    }

    /**
     * The tile host keeps this process bound while the tile is on screen, so Android lets it
     * start a foreground service. If that's ever refused, fall back to the invisible activity.
     */
    private fun toggle(turningOn: Boolean) {
        try {
            if (turningOn) DebugSessionService.start(this) else DebugSessionService.stop(this)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't toggle from the tile, using the activity: $e")
            runCatching {
                startActivity(Intent(this, ToggleActivity::class.java)
                    .putExtra(ToggleActivity.TURN_ON, turningOn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> =
        CallbackToFutureAdapter.getFuture { completer ->
            val builder = ResourceBuilders.Resources.Builder().setVersion(RESOURCES_VERSION)
            mapOf(
                RES_ADB to R.drawable.ic_adb,
                RES_SCALLOP_FILLED to R.drawable.scallop_filled,
            ).forEach { (id, res) ->
                builder.addIdToImageMapping(
                    id,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build(),
                        )
                        .build(),
                )
            }
            completer.set(builder.build())
            "AdbTileService.onTileResourcesRequest"
        }

    private enum class Motion { NONE, TAPPED_ON, TAPPED_OFF, ARRIVED }

    private fun MaterialScope.layout(phase: Phase, motion: Motion, screenDp: Float): LayoutElementBuilders.LayoutElement {
        val ctx = this@AdbTileService
        val ready = Adb.canWrite(ctx)

        val active = ready && phase == Phase.ON
        val timer = if (active) DebugSessionService.idleTimer else null
        val title = when {
            !ready -> "Tap to set up"
            active -> Adb.wifiAddress(ctx) ?: "No Wi-Fi"
            phase == Phase.CONNECTING -> "Connecting…"
            else -> "Off"
        }
        // Reserve space for the three lines as soon as connecting starts.
        // A single status line leaves room for a larger toggle when idle.
        val scale = screenDp / 192f
        val font = scale / deviceConfiguration.fontScale.coerceAtLeast(1f)
        val compact = ready && phase != Phase.OFF
        val size = (if (compact) SMALL else LARGE) * scale
        val moving = motion == Motion.TAPPED_ON || motion == Motion.TAPPED_OFF
        val direction = if (motion == Motion.TAPPED_ON) 1f else -1f
        val centerShift = if (moving) direction * scale * (TOP_DIFF + (LARGE - SMALL) / 2) else 0f
        val titleShift = if (moving) direction * scale * (TOP_DIFF + LARGE - SMALL) else 0f
        fun gap(height: Float) = LayoutElementBuilders.Spacer.Builder().setHeight(dp(height * scale)).build()
        val stack = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(gap(if (compact) 15f else 15f + TOP_DIFF))
            .addContent(scallop(phase, ready, motion, size, centerShift))
            .addContent(gap(3f))
            .addContent(label(title, (if (active) 18f else 21f) * font, colorScheme.onSurface,
                width = screenDp * 0.89f, shift = titleShift))
        if (active) {
            val port = when {
                Adb.wifiAddress(ctx) == null -> "Waiting for Wi-Fi"
                Adb.tlsPort != null -> "Port ${Adb.tlsPort}"
                !Adb.canDiscover(ctx) || DebugSessionService.portSearchStarted == null -> "Port unknown"
                else -> "Finding port…"
            }
            stack.addContent(label(port, 14f * font, colorScheme.tertiary, width = screenDp * 0.75f))
            if (timer != null) {
                stack.addContent(gap(4f))
                stack.addContent(countdown(timer, scale, font))
            }
        }
        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
            .addContent(stack.build()).build()
    }

    private fun label(
        value: String,
        size: Float,
        color: LayoutColor,
        width: Float,
        live: DynamicString? = null,
        shift: Float = 0f,
    ): LayoutElementBuilders.LayoutElement {
        val style = LayoutElementBuilders.FontStyle.Builder()
            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
            .setColor(argb(color.staticArgb))
            .setSize(DimensionBuilders.sp(if (value.length >= 14) size * 0.9f else size))
        val text = LayoutElementBuilders.Text.Builder()
            .setFontStyle(style.build()).setMaxLines(1)
        if (live == null) {
            text.setText(value)
        } else {
            text.setText(TypeBuilders.StringProp.Builder(value).setDynamicValue(live).build())
                .setLayoutConstraintsForDynamicText(TypeBuilders.StringLayoutConstraint.Builder("88:88").build())
        }
        val box = LayoutElementBuilders.Box.Builder().setWidth(dp(width))
        if (shift != 0f) {
            box.setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setTransformation(ModifiersBuilders.Transformation.Builder()
                    .setTranslationY(slideFrom(shift)).build()).build())
        }
        return box.addContent(text.build()).build()
    }

    private fun MaterialScope.countdown(timer: IdleTimer, scale: Float, font: Float): LayoutElementBuilders.Box {
        val now = SystemClock.elapsedRealtime()
        val initial = timer.remainingSeconds(now)
        val end = Instant.ofEpochSecond(timer.deadlineEpochSeconds(now, System.currentTimeMillis()))
        val delta = DynamicInstant.platformTimeWithSecondsPrecision()
            .durationUntil(DynamicInstant.withSecondsPrecision(end)).toIntSeconds()
        val seconds = DynamicInt32.onCondition(delta.gt(0)).use(delta).elseUse(0)
        val twoDigits = DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build()
        val live = seconds.div(60).format()
            .concat(DynamicString.constant(":")).concat(seconds.rem(60).format(twoDigits))

        // The renderer shrinks the tinted layer from both ends without relaying out the text.
        val fraction = TypeBuilders.FloatProp.Builder(initial.toFloat() / IDLE_SECONDS)
            .setDynamicValue(seconds.div(IDLE_SECONDS.toFloat())).build()
        val width = 112f * scale
        val height = 24f * scale
        fun pill(color: Int, fill: Boolean = false): LayoutElementBuilders.Box.Builder {
            val mods = ModifiersBuilders.Modifiers.Builder().setBackground(
                ModifiersBuilders.Background.Builder().setColor(argb(color))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(height / 2)).build()).build(),
            )
            if (fill) mods.setTransformation(ModifiersBuilders.Transformation.Builder().setScaleX(fraction).build())
            return LayoutElementBuilders.Box.Builder().setWidth(dp(width)).setHeight(dp(height))
                .setModifiers(mods.build())
        }
        // Give the changing digits their own single-line constraint. The Wear renderer
        // can wrap a combined dynamic label at the space and hide the entire second line.
        val ink = colorScheme.onPrimaryContainer
        val readout = LayoutElementBuilders.Row.Builder()
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(label("Auto-off", 13f * font, ink, 57f * scale))
            .addContent(label(timerDigits(initial), 13f * font, ink, 39f * scale, live))
            .build()
        return pill(colorScheme.primaryContainer.staticArgb)
            .addContent(pill(0x26FFFFFF, fill = true).build())
            .addContent(readout)
            .build()
    }

    private fun MaterialScope.scallop(phase: Phase, ready: Boolean, motion: Motion, sizeDp: Float, centerShift: Float): LayoutElementBuilders.LayoutElement {
        val on = phase == Phase.ON && Adb.wifiAddress(this@AdbTileService) != null
        val muted = colorScheme.surfaceContainerHigh.staticArgb
        val accent = colorScheme.primary.staticArgb
        val ink = colorScheme.onPrimary.staticArgb
        val fillColor = when {
            !ready || phase == Phase.OFF || (phase == Phase.ON && !on) -> muted
            on -> accent
            else -> colorScheme.primaryContainer.staticArgb
        }
        val glyphColor = when {
            !ready -> colorScheme.onSurface.staticArgb
            on -> ink
            phase == Phase.CONNECTING -> colorScheme.onPrimaryContainer.staticArgb
            else -> accent
        }
        val (fillFrom, glyphFrom) = when (motion) {
            Motion.TAPPED_ON -> muted to accent
            Motion.TAPPED_OFF -> accent to ink
            Motion.ARRIVED -> colorScheme.primaryContainer.staticArgb to colorScheme.onPrimaryContainer.staticArgb
            Motion.NONE -> fillColor to glyphColor
        }

        // The scallop turns; the robot stays upright. Every rotation is a whole number of lobes,
        // so the shape comes to rest looking exactly as it started.
        val rotation: DimensionBuilders.DegreesProp? = when {
            // Spins from the moment of the tap until debugging is on, so it never looks stuck.
            phase == Phase.CONNECTING -> degrees(LOBE_DEGREES, CONNECTING_SPIN_SPEC)
            // Connected: carry on turning one more lobe, slowing to a stop as it fills in.
            motion == Motion.ARRIVED -> degrees(LOBE_DEGREES, SETTLE_SPEC)
            // Turning off: wind down backwards, slowing to a stop as it empties.
            motion == Motion.TAPPED_OFF -> degrees(-2 * LOBE_DEGREES, SETTLE_SPEC)
            else -> null
        }

        fun layer(res: String, color: Int, from: Int, layerSize: Float, spins: Boolean): LayoutElementBuilders.LayoutElement {
            @Suppress("DEPRECATION")
            val image = LayoutElementBuilders.Image.Builder()
                .setResourceId(res)
                .setWidth(dp(layerSize))
                .setHeight(dp(layerSize))
                .setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(colorProp(color, from)).build())
            if (spins && rotation != null) {
                image.setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setTransformation(ModifiersBuilders.Transformation.Builder().setRotation(rotation).build())
                        .build(),
                )
            }
            return image.build()
        }

        val click = if (ready) {
            ModifiersBuilders.Clickable.Builder()
                .setId(if (phase == Phase.OFF) TileCommand.START.id else TileCommand.STOP.id)
                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                .build()
        } else {
            ModifiersBuilders.Clickable.Builder()
                .setId(CLICK_SETUP)
                .setOnClick(
                    ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(
                            ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(packageName)
                                .setClassName(MainActivity::class.java.name)
                                .build(),
                        )
                        .build(),
                )
                .build()
        }

        val modifiers = ModifiersBuilders.Modifiers.Builder()
            .setClickable(click)
            // A round touch target, so any press highlight the system still draws is a circle.
            .setBackground(
                ModifiersBuilders.Background.Builder()
                    .setColor(argb(COLOR_CLEAR))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(sizeDp / 2)).build())
                    .build(),
            )
            .setSemantics(
                ModifiersBuilders.Semantics.Builder()
                    .setContentDescription(
                        when {
                            !ready -> "Set up wireless debugging"
                            phase == Phase.OFF -> "Turn on wireless debugging"
                            else -> "Turn off wireless debugging"
                        },
                    )
                    .build(),
            )
        // The host lays out the destination immediately. Start at the previous
        // bounds so both the center and the diameter move continuously.
        if (centerShift != 0f) {
            val ratio = if (motion == Motion.TAPPED_ON) LARGE / SMALL else SMALL / LARGE
            val scale = TypeBuilders.FloatProp.Builder(1f)
                .setDynamicValue(DynamicBuilders.DynamicFloat.animate(ratio, 1f, MOVE_SPEC))
                .build()
            modifiers.setTransformation(
                ModifiersBuilders.Transformation.Builder()
                    .setScaleX(scale).setScaleY(scale).setTranslationY(slideFrom(centerShift)).build(),
            )
        }

        val glyphDp = sizeDp * 0.57f
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(sizeDp))
            .setHeight(dp(sizeDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(modifiers.build())
            .addContent(layer(RES_SCALLOP_FILLED, fillColor, fillFrom, sizeDp, spins = true))
            .addContent(layer(RES_ADB, glyphColor, glyphFrom, glyphDp, spins = false))
            .build()
    }

    private fun slideFrom(offset: Float): DimensionBuilders.DpProp =
        DimensionBuilders.DpProp.Builder(0f)
            .setDynamicValue(DynamicBuilders.DynamicFloat.animate(offset, 0f, MOVE_SPEC))
            .build()

    private fun degrees(to: Float, spec: AnimationParameterBuilders.AnimationSpec): DimensionBuilders.DegreesProp =
        DimensionBuilders.DegreesProp.Builder(to)
            .setDynamicValue(DynamicBuilders.DynamicFloat.animate(0f, to, spec))
            .build()

    private fun colorProp(color: Int, from: Int): ColorBuilders.ColorProp =
        if (from == color) {
            argb(color)
        } else {
            ColorBuilders.ColorProp.Builder(color)
                .setDynamicValue(DynamicBuilders.DynamicColor.animate(from, color, COLOR_SPEC))
                .build()
        }

    companion object {
        private const val TAG = "AdbTile"
        private const val RESOURCES_VERSION = "3"
        private const val CLICK_SETUP = "setup"
        private const val RES_ADB = "adb"
        private const val RES_SCALLOP_FILLED = "scallop_filled"

        private const val LOBE_DEGREES = 36f
        private const val COLOR_CLEAR = 0x00FFFFFF
        private val FALLBACK = ColorScheme(
            primary = LayoutColor(0xFFCBB2FF.toInt()),
            onPrimary = LayoutColor(0xFF301450.toInt()),
            primaryContainer = LayoutColor(0xFF49316E.toInt()),
            onPrimaryContainer = LayoutColor(0xFFF6EDFF.toInt()),
            tertiary = LayoutColor(0xFF80EBD3.toInt()),
            surfaceContainerHigh = LayoutColor(0xFF322B40.toInt()),
            onSurface = LayoutColor(0xFFF9F5FF.toInt()),
        )

        // What the tile last drew. Redrawing the same thing would restart its animations
        // mid-flight, so the app skips requests that wouldn't change anything (see [needsRedraw]).
        @Volatile private var lastPhase: Phase? = null
        @Volatile private var lastSignature: String? = null

        private fun signature(ctx: Context, phase: Phase): String {
            val state = "$phase|${Adb.canWrite(ctx)}"
            if (phase != Phase.ON) return state
            val deadline = DebugSessionService.idleTimer?.deadlineElapsed
            return "$state|${Adb.wifiAddress(ctx)}:${Adb.tlsPort}|$deadline|${Adb.canDiscover(ctx)}|${DebugSessionService.portSearchStarted}"
        }

        /** True if the tile would look different from what it's showing now. */
        fun needsRedraw(ctx: Context): Boolean =
            signature(ctx, DebugSessionService.displayPhase(ctx)) != lastSignature

        private fun spec(
            durationMs: Long,
            easing: AnimationParameterBuilders.Easing,
            repeatForever: Boolean = false,
        ) = AnimationParameterBuilders.AnimationSpec.Builder()
            .setAnimationParameters(
                AnimationParameterBuilders.AnimationParameters.Builder()
                    .setDurationMillis(durationMs)
                    .setEasing(easing)
                    .build(),
            )
            .apply {
                if (repeatForever) {
                    setRepeatable(
                        AnimationParameterBuilders.Repeatable.Builder()
                            .setRepeatMode(AnimationParameterBuilders.REPEAT_MODE_RESTART)
                            .build(), // no iteration count: repeats until the layout changes
                    )
                }
            }
            .build()

        private fun bezier(x1: Float, y1: Float, x2: Float, y2: Float) =
            AnimationParameterBuilders.Easing.cubicBezier(x1, y1, x2, y2)

        private const val LARGE = 106f
        private const val SMALL = 82f
        private const val TOP_DIFF = 10f
        private const val MOVE_MS = 460L
        private val MOVE_SPEC = spec(MOVE_MS, bezier(0.22f, 0.85f, 0.28f, 1f))

        // Fast Wi-Fi can become ready before the tap animation finishes.
        @Volatile private var connectingUntil = 0L
        fun arrivalDelay(now: Long): Long {
            if (DebugSessionService.phase != Phase.ON) return 0L
            return arrivalDelayMs(
                now,
                if (lastPhase == Phase.CONNECTING) connectingUntil else 0L,
                DebugSessionService.portSearchStarted,
                Adb.tlsPort,
            )
        }
        private val SETTLE_SPEC = spec(900L, bezier(0.05f, 0.7f, 0.1f, 1f)) // emphasized decelerate
        private val COLOR_SPEC = spec(520L, bezier(0.2f, 0f, 0f, 1f)) // emphasized
        // Steady and linear, so the loop has no visible seam: about 150 degrees a second.
        private val CONNECTING_SPIN_SPEC = spec(240L, bezier(0f, 0f, 1f, 1f), repeatForever = true)
    }
}
