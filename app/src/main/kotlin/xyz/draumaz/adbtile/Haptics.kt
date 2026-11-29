package xyz.draumaz.adbtile

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** The tap feel, matching WristBridge's tiles: a click that swells on, a soft fall off. */
object Haptics {
    // Built once and kept, so a tap only costs the vibrate call itself.
    private var vibrator: Vibrator? = null
    private var onEffect: VibrationEffect? = null
    private var offEffect: VibrationEffect? = null

    /** Looks up the vibrator and builds both effects ahead of the first tap. */
    fun warmUp(ctx: Context) {
        if (vibrator != null) return
        val v = ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        if (!v.hasVibrator()) return
        onEffect = effect(v, turningOn = true)
        offEffect = effect(v, turningOn = false)
        vibrator = v
    }

    fun toggle(ctx: Context, turningOn: Boolean) {
        warmUp(ctx)
        val v = vibrator ?: return
        runCatching { v.vibrate(if (turningOn) onEffect!! else offEffect!!) }
    }

    private fun effect(vibrator: Vibrator, turningOn: Boolean): VibrationEffect {
        val primitives = vibrator.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_CLICK,
            VibrationEffect.Composition.PRIMITIVE_TICK,
            VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
            VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
        )
        return when {
            !primitives -> VibrationEffect.createPredefined(
                if (turningOn) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_CLICK,
            )
            turningOn -> VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.75f, 20)
                .compose()
            else -> VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.65f)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.45f, 15)
                .compose()
        }
    }
}
