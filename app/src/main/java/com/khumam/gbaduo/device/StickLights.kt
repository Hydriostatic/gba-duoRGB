package com.khumam.gbaduo.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream

/**
 * The AYN Thor's stick rings (one SN3112 LED chip per stick), as plain sysfs files any app may write:
 * `enable` (1/0) and `brightness` (`1-R:G:B`, 0..255 each). The chip has no brightness of its own, so the
 * brightness the user picked in AYN's settings is multiplied into the colour.
 *
 * AYN's settings app keeps the user's own colour in three Settings.System keys; they are only ever read here,
 * never written, and the chips are given that colour back when a game stops.
 * Sources: mkaflowski/AmbiAnalog (ThorLeds.kt), overclockedhq/Rift-Launcher (JoystickLight.kt).
 */
object StickLights {
    private const val LEFT = "/sys/class/sn3112l/led"
    private const val RIGHT = "/sys/class/sn3112r/led"
    private val DIRS = arrayOf(LEFT, RIGHT)

    const val KEY_COLOR = "joystick_led_light_picker_color"      // "#AARRGGBB,#AARRGGBB" (left, right)
    const val KEY_ENABLED = "joystick_light_enabled"             // "1,1"
    const val KEY_BRIGHTNESS = "led_light_brightness_percent"    // "0.5"
    private const val AYN_DEFAULT = 0x2BE0D8

    /** True when both chips are there and writable (a Thor). Anything else: the option does nothing. */
    fun available(): Boolean = DIRS.all { File(it, "brightness").canWrite() }

    private fun write(dir: String, file: String, value: String): Boolean = try {
        FileOutputStream(File(dir, file)).use { it.write(value.toByteArray(Charsets.US_ASCII)) }
        true
    } catch (_: Exception) {
        false
    }

    private fun setOne(dir: String, rgb: Int, brightness: Float) {
        val r = ((rgb shr 16 and 255) * brightness).toInt()
        val g = ((rgb shr 8 and 255) * brightness).toInt()
        val b = ((rgb and 255) * brightness).toInt()
        write(dir, "enable", "1")
        write(dir, "brightness", "1-$r:$g:$b")
    }

    /** The brightness the user picked in AYN's settings, 0.5 if unknown. */
    fun userBrightness(context: Context): Float = try {
        val f = Settings.System.getString(context.contentResolver, KEY_BRIGHTNESS)?.trim()?.toFloat() ?: 0.5f
        if (f > 0f && f <= 1f) f else 0.5f
    } catch (_: Exception) {
        0.5f
    }

    /** Both rings to [rgb] (0xRRGGBB) at the user's brightness. */
    fun set(context: Context, rgb: Int) {
        if (!available()) return
        val b = userBrightness(context)
        DIRS.forEach { setOne(it, rgb, b) }
    }

    /** The rings back to the colour (and on/off) saved in AYN's settings. */
    fun restore(context: Context) {
        if (!available()) return
        val cr = context.contentResolver
        val colors = Settings.System.getString(cr, KEY_COLOR)?.split(",").orEmpty()
        val enabled = Settings.System.getString(cr, KEY_ENABLED)?.split(",").orEmpty()
        val b = userBrightness(context)
        DIRS.forEachIndexed { i, dir ->
            val rgb = colors.getOrNull(i)?.trim()?.removePrefix("#")?.toLongOrNull(16)?.let { (it and 0xFFFFFF).toInt() } ?: AYN_DEFAULT
            setOne(dir, rgb, b)
            write(dir, "enable", if (enabled.getOrNull(i)?.trim() == "1") "1" else "0")
        }
    }

    /** "#RRGGBB" (or "RRGGBB") to 0xRRGGBB, or null. */
    fun parse(text: String?): Int? {
        val hex = text?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6) return null
        return hex.toIntOrNull(16)
    }

    fun format(rgb: Int): String = String.format("#%06X", rgb and 0xFFFFFF)
}

/**
 * One game's stick colour while it is being played. AYN's settings app puts the user's colour back when the screen
 * turns on and when its keys change, so the game's colour is written again after those (a moment later, so it lands
 * after AYN's). [pause]/[resume] follow the game leaving and coming back to the foreground; [release] restores the
 * user's colour for good.
 */
class StickLightSession private constructor(private val context: Context, private val rgb: Int) {
    private val main = Handler(Looper.getMainLooper())
    private var active = false
    private val reapply = Runnable { if (active) StickLights.set(context, rgb) }

    private fun schedule() {
        main.removeCallbacks(reapply)
        main.postDelayed(reapply, 400)
        main.postDelayed(reapply, 1500)
    }

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = schedule()
    }

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = schedule()
    }

    private var listening = false

    fun resume() {
        if (active) return
        active = true
        StickLights.set(context, rgb)
        if (!listening) {
            listening = true
            ContextCompat.registerReceiver(context, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
            val cr = context.contentResolver
            for (key in arrayOf(StickLights.KEY_COLOR, StickLights.KEY_ENABLED, StickLights.KEY_BRIGHTNESS)) {
                runCatching { cr.registerContentObserver(Settings.System.getUriFor(key), false, observer) }
            }
        }
    }

    fun pause() {
        if (!active) return
        active = false
        main.removeCallbacks(reapply)
        StickLights.restore(context)
    }

    fun release() {
        pause()
        if (listening) {
            listening = false
            runCatching { context.unregisterReceiver(screenOn) }
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    companion object {
        /** A session for [color] ("#RRGGBB" from the game's settings), or null when the game has none or this is no Thor. */
        fun forGame(context: Context, color: String?): StickLightSession? {
            val rgb = StickLights.parse(color) ?: return null
            if (!StickLights.available()) return null
            return StickLightSession(context.applicationContext, rgb)
        }
    }
}
