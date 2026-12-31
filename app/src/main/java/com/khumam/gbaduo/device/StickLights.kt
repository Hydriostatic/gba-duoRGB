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
 * never written, and the chips get that colour back whenever GBADuo RGB is not in front.
 * Sources: mkaflowski/AmbiAnalog (ThorLeds.kt), overclockedhq/Rift-Launcher (JoystickLight.kt).
 *
 * Who decides the colour, from strongest to weakest:
 *  1. the newest [claim] still held (a game while it plays, the Stick lights page while it previews a colour);
 *     a claim of `null` means "the user's AYN colour" (a game with no colour of its own);
 *  2. the menu colour (Settings > Stick lights in the menu), while any of the app's screens is in front;
 *  3. the user's AYN colour, when the app is in the background or nothing is set.
 * AYN's settings app puts its colour back when the screen turns on and when its keys change, so ours is written
 * again a moment after those.
 */
object StickLights {
    private const val LEFT = "/sys/class/sn3112l/led"
    private const val RIGHT = "/sys/class/sn3112r/led"
    private val DIRS = arrayOf(LEFT, RIGHT)

    const val KEY_COLOR = "joystick_led_light_picker_color"      // "#AARRGGBB,#AARRGGBB" (left, right)
    const val KEY_ENABLED = "joystick_light_enabled"             // "1,1"
    const val KEY_BRIGHTNESS = "led_light_brightness_percent"    // "0.5"
    private const val AYN_DEFAULT = 0x2BE0D8

    private const val PREFS = "stick_lights"
    private const val PREF_MENU = "menu"

    /** True when both chips are there and writable (a Thor). Anything else: the option does nothing. */
    fun available(): Boolean = DIRS.all { File(it, "brightness").canWrite() }

    // ---- raw writes -----------------------------------------------------------------------------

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

    private fun set(context: Context, rgb: Int) {
        val b = userBrightness(context)
        DIRS.forEach { setOne(it, rgb, b) }
    }

    /** The rings back to the colour (and on/off) saved in AYN's settings. */
    private fun restore(context: Context) {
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

    // ---- colours as text ------------------------------------------------------------------------

    /** "#RRGGBB" (or "RRGGBB") to 0xRRGGBB, or null. */
    fun parse(text: String?): Int? {
        val hex = text?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6) return null
        return hex.toIntOrNull(16)
    }

    fun format(rgb: Int): String = String.format("#%06X", rgb and 0xFFFFFF)

    // ---- the menu colour ------------------------------------------------------------------------

    fun menuColor(context: Context): Int? =
        parse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_MENU, null))

    fun setMenuColor(context: Context, rgb: Int?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (rgb == null) remove(PREF_MENU) else putString(PREF_MENU, format(rgb))
        }.apply()
        update(context)
    }

    // ---- who decides ----------------------------------------------------------------------------

    private class Claim(val owner: Any, val rgb: Int?)

    private val claims = ArrayList<Claim>()
    private var foreground = false
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastWritten: Int? = -1          // what the chips hold now: a colour, null = AYN's, -1 = unknown

    /** [owner] decides the colour (`null`: the user's AYN colour) until it calls [release]. Main thread. */
    fun claim(context: Context, owner: Any, rgb: Int?) {
        claims.removeAll { it.owner === owner }
        claims.add(Claim(owner, rgb))
        update(context)
    }

    fun release(context: Context, owner: Any) {
        if (claims.removeAll { it.owner === owner }) update(context)
    }

    /** From GbaDuoApp: whether any of the app's own screens is in front. */
    fun setForeground(context: Context, inFront: Boolean) {
        if (foreground == inFront) return
        foreground = inFront
        update(context)
    }

    private fun wanted(context: Context): Int? = when {
        !foreground && claims.isEmpty() -> null
        claims.isNotEmpty() -> claims.last().rgb
        else -> menuColor(context)
    }

    /** Writes what [wanted] says (in a moment, so a screen change doesn't flicker through the colours in between). */
    private fun update(context: Context) {
        app = context.applicationContext
        main.removeCallbacks(applyNow)
        main.postDelayed(applyNow, 120)
    }

    private val applyNow = Runnable {
        val ctx = app ?: return@Runnable
        listen(ctx)
        if (!available()) return@Runnable
        val rgb = wanted(ctx)
        if (rgb == null) {
            if (lastWritten != null) restore(ctx)
        } else {
            set(ctx, rgb)
            schedule()   // AYN's settings app may still be putting its colour back (screen on, unlock)
        }
        lastWritten = rgb
    }

    // ---- writing ours again after AYN's settings app --------------------------------------------
    // Registered once and kept for the life of the app: after the screen locks, the app's screens stop (the sticks get
    // the AYN colour), and on unlock AYN writes its colour again just as ours comes back, so both events re-apply ours.

    private var listening = false
    private val reapply = Runnable {
        val ctx = app ?: return@Runnable
        if (available()) wanted(ctx)?.let { set(ctx, it) }
    }

    private fun schedule() {
        main.removeCallbacks(reapply)
        main.postDelayed(reapply, 400)
        main.postDelayed(reapply, 1200)
        main.postDelayed(reapply, 2500)
    }

    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            lastWritten = -1   // whatever the chips hold now, write ours again
            update(c)
        }
    }

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = schedule()
    }

    private fun listen(context: Context) {
        if (listening) return
        listening = true
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) }
        ContextCompat.registerReceiver(context, screenEvents, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        for (key in arrayOf(KEY_COLOR, KEY_ENABLED, KEY_BRIGHTNESS)) {
            runCatching { context.contentResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer) }
        }
    }
}
