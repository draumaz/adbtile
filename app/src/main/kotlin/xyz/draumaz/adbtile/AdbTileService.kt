package xyz.draumaz.adbtile

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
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
import androidx.wear.protolayout.expression.ProtoLayoutExperimental
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import xyz.draumaz.adbtile.DebugSessionService.Phase

/**
 * The tile: one big scallop that turns wireless debugging on and off. Outlined when off, filled
 * when on, and spinning the whole time Wi-Fi is connecting. A tap buzzes and pops it, like
 * WristBridge's buttons.
 */
class AdbTileService : TileService() {

    private val main = Handler(Looper.getMainLooper())

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            // The toggle button only exists when the app has its permission, so a tap on it can
            // be acted on straight away. Buzz before anything else, deciding from what the tile
            // was showing when it was tapped: no system calls between the tap and the buzz.
            val tapped = requestParams.currentState.lastClickableId == CLICK_TOGGLE
            // (After the app restarts, it doesn't know what the tile shows; read the real state.)
            val shown = lastPhase ?: DebugSessionService.displayPhase(this)
            val turningOn = tapped && shown == Phase.OFF
            if (tapped) Haptics.toggle(this, turningOn)

            // Draw where it's going right away; the service only redraws when it gets there.
            val phase = when {
                !tapped -> DebugSessionService.displayPhase(this)
                turningOn -> Phase.CONNECTING
                else -> Phase.OFF
            }

            val previous = lastPhase
            lastPhase = phase
            lastSignature = signature(this, phase)
            val motion = when {
                tapped && turningOn -> Motion.TAPPED_ON
                tapped -> Motion.TAPPED_OFF
                previous == Phase.CONNECTING && phase == Phase.ON -> Motion.ARRIVED
                else -> Motion.NONE
            }

            val device = requestParams.deviceConfiguration
            // The tile uses fixed colours, so skip reading the system's dynamic colour theme.
            val root = materialScope(this, device, allowDynamicTheme = false) {
                layout(phase, motion, device.screenWidthDp.toFloat())
            }
            completer.set(
                TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    // The service redraws the tile when the state changes; this is a backstop.
                    .setFreshnessIntervalMillis(5 * 60_000L)
                    .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                    .build(),
            )
            // Start or stop only once the new layout is on its way, so the animation isn't held up.
            if (tapped) main.post { toggle(turningOn) } else main.post { Haptics.warmUp(this) }
            "AdbTileService.onTileRequest"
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
                startActivity(Intent(this, ToggleActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
                RES_SCALLOP_OUTLINED to R.drawable.scallop_outlined,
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

        // Two short lines rather than one long one: the screen narrows quickly towards the
        // bottom, and "192.168.0.138:42977" on one line gets clipped by the curve.
        val (line1, line2) = when {
            !ready -> "Tap to set up" to ""
            phase == Phase.ON -> (Adb.wifiAddress(ctx) ?: "On") to (Adb.tlsPort?.let { "port $it" } ?: "")
            phase == Phase.CONNECTING -> "Connecting…" to ""
            else -> "Off" to ""
        }
        val textWidth = dp(screenDp * TEXT_WIDTH_FRACTION)
        val size = (screenDp * SCALLOP_FRACTION).coerceIn(72f, 120f)
        // The scallop and the two lines under it are centred as one group, so the scallop
        // sits a little above the middle and the text lands where the round screen is still
        // wide, clear of the curve at the bottom.
        val centre = screenDp / 2 - (GAP_DP + TEXT_BLOCK_DP) / 2
        val scallopTop = centre - size / 2
        val textTop = centre + size / 2 + GAP_DP

        // Each piece is placed against the whole screen rather than stacked in a column, so
        // the scallop never moves when the text under it changes, and nothing is clipped to a
        // fixed height.
        fun placed(
            topPadding: Float,
            align: Int,
            content: LayoutElementBuilders.LayoutElement,
        ) = LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(align)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setPadding(
                        ModifiersBuilders.Padding.Builder()
                            .setTop(dp(topPadding))
                            .build(),
                    )
                    .build(),
            )
            .addContent(content)
            .build()

        val lines = LayoutElementBuilders.Column.Builder()
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(label(line1, textWidth, if (phase == Phase.ON) COLOR_ON else COLOR_MUTED, fades = true))
            .addContent(label(line2, textWidth, COLOR_MUTED, fades = true))
            .build()

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .addContent(
                placed(
                    topPadding = scallopTop,
                    align = LayoutElementBuilders.VERTICAL_ALIGN_TOP,
                    content = scallop(phase, ready, motion, size),
                ),
            )
            .addContent(placed(topPadding = textTop, align = LayoutElementBuilders.VERTICAL_ALIGN_TOP, content = lines))
            .build()
    }

    /**
     * One line of text, kept inside a width that clears the round screen's edges. With [fades],
     * a change of text fades the old line out and the new one in, rather than swapping.
     */
    @OptIn(markerClass = [ProtoLayoutExperimental::class]) // content-update fades
    private fun MaterialScope.label(
        s: String,
        width: DimensionBuilders.DpProp,
        color: Int,
        fades: Boolean = false,
    ): LayoutElementBuilders.LayoutElement {
        val box = LayoutElementBuilders.Box.Builder()
            .setWidth(width)
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            // An empty line still takes its height, so the layout never reflows.
            .addContent(text(s.ifEmpty { " " }.layoutString, typography = Typography.LABEL_MEDIUM, color = LayoutColor(color), maxLines = 1))
        if (fades) {
            box.setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setContentUpdateAnimation(
                        ModifiersBuilders.AnimatedVisibility.Builder()
                            .setEnterTransition(
                                ModifiersBuilders.EnterTransition.Builder()
                                    .setFadeIn(ModifiersBuilders.FadeInTransition.Builder().setInitialAlpha(0f).setAnimationSpec(TEXT_IN_SPEC).build())
                                    .build(),
                            )
                            .setExitTransition(
                                ModifiersBuilders.ExitTransition.Builder()
                                    .setFadeOut(ModifiersBuilders.FadeOutTransition.Builder().setTargetAlpha(0f).setAnimationSpec(TEXT_OUT_SPEC).build())
                                    .build(),
                            )
                            .build(),
                    )
                    .build(),
            )
        }
        return box.build()
    }

    private fun scallop(phase: Phase, ready: Boolean, motion: Motion, sizeDp: Float): LayoutElementBuilders.LayoutElement {
        val on = phase == Phase.ON
        // Three layers: an outline, a fill on top of it whose opacity fades in and out (so the
        // shape never swaps abruptly), and the robot.
        val outlineColor = when {
            !ready -> COLOR_UNAVAILABLE
            phase == Phase.OFF -> COLOR_OUTLINE
            else -> COLOR_ON
        }
        val fillColor = if (on) COLOR_ON else COLOR_CLEAR
        val glyphColor = when {
            !ready -> COLOR_UNAVAILABLE
            on -> COLOR_GLYPH_ON
            else -> COLOR_GLYPH_OFF
        }

        // Where each colour animates from when the state just changed.
        val outlineFrom = when (motion) {
            Motion.TAPPED_ON -> COLOR_OUTLINE
            Motion.TAPPED_OFF -> COLOR_ON
            else -> outlineColor
        }
        val (fillFrom, glyphFrom) = when (motion) {
            Motion.TAPPED_OFF -> COLOR_ON to COLOR_GLYPH_ON
            Motion.ARRIVED -> COLOR_CLEAR to COLOR_GLYPH_OFF
            else -> fillColor to glyphColor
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
                .setId(CLICK_TOGGLE)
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
        // A soft, springy breath: on a tap, and a gentler one when it finishes connecting.
        val popFrom = when (motion) {
            Motion.TAPPED_ON, Motion.TAPPED_OFF -> 0.94f
            Motion.ARRIVED -> 0.97f
            Motion.NONE -> null
        }
        if (popFrom != null) {
            val scale = TypeBuilders.FloatProp.Builder(1f)
                .setDynamicValue(DynamicBuilders.DynamicFloat.animate(popFrom, 1f, POP_SPEC))
                .build()
            modifiers.setTransformation(
                ModifiersBuilders.Transformation.Builder().setScaleX(scale).setScaleY(scale).build(),
            )
        }

        val glyphDp = sizeDp * 0.38f
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(sizeDp))
            .setHeight(dp(sizeDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(modifiers.build())
            .addContent(layer(RES_SCALLOP_OUTLINED, outlineColor, outlineFrom, sizeDp, spins = true))
            .addContent(layer(RES_SCALLOP_FILLED, fillColor, fillFrom, sizeDp, spins = true))
            .addContent(layer(RES_ADB, glyphColor, glyphFrom, glyphDp, spins = false))
            .build()
    }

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
        private const val RESOURCES_VERSION = "2"
        private const val CLICK_TOGGLE = "toggle"
        private const val CLICK_SETUP = "setup"
        private const val RES_ADB = "adb"
        private const val RES_SCALLOP_FILLED = "scallop_filled"
        private const val RES_SCALLOP_OUTLINED = "scallop_outlined"

        /** The scallop's share of the screen width: 100 dp on a 192 dp Pixel Watch 2. */
        private const val SCALLOP_FRACTION = 0.52f
        /** Roughly two lines of label text, for centring the scallop and text together. */
        private const val TEXT_BLOCK_DP = 34f
        /** Text stays within this share of the width, clear of the round screen's edges. */
        private const val TEXT_WIDTH_FRACTION = 0.6f
        private const val GAP_DP = 6f
        /** The scallop has ten lobes. */
        private const val LOBE_DEGREES = 36f

        // Same palette as WristBridge's tiles.
        private const val COLOR_ON = 0xFFFFFFFF.toInt()
        private const val COLOR_OUTLINE = 0xFF8A949E.toInt()
        private const val COLOR_UNAVAILABLE = 0xFF3A3F45.toInt()
        private const val COLOR_GLYPH_ON = 0xFF000000.toInt()
        private const val COLOR_GLYPH_OFF = 0xFFFFFFFF.toInt()
        private const val COLOR_MUTED = 0xFF90A4AE.toInt()
        private const val COLOR_CLEAR = 0x00FFFFFF

        // What the tile last drew. Redrawing the same thing would restart its animations
        // mid-flight, so the app skips requests that wouldn't change anything (see [needsRedraw]).
        @Volatile private var lastPhase: Phase? = null
        @Volatile private var lastSignature: String? = null

        private fun signature(ctx: Context, phase: Phase): String =
            "$phase|${Adb.canWrite(ctx)}|" + if (phase == Phase.ON) "${Adb.wifiAddress(ctx)}:${Adb.tlsPort}" else ""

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

        // Unhurried motion, tuned to feel calm rather than snappy.
        private val POP_SPEC = spec(520L, bezier(0.34f, 1.3f, 0.64f, 1f)) // soft spring, slight overshoot
        private val SETTLE_SPEC = spec(900L, bezier(0.05f, 0.7f, 0.1f, 1f)) // emphasized decelerate
        private val COLOR_SPEC = spec(520L, bezier(0.2f, 0f, 0f, 1f)) // emphasized
        private val TEXT_IN_SPEC = spec(420L, bezier(0.05f, 0.7f, 0.1f, 1f))
        private val TEXT_OUT_SPEC = spec(200L, bezier(0.3f, 0f, 0.8f, 0.15f)) // emphasized accelerate
        // Steady and linear, so the loop has no visible seam: about 150 degrees a second.
        private val CONNECTING_SPIN_SPEC = spec(240L, bezier(0f, 0f, 1f, 1f), repeatForever = true)
    }
}
