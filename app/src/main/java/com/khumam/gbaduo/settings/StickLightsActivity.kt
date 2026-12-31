package com.khumam.gbaduo.settings

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import com.khumam.gbaduo.R
import com.khumam.gbaduo.companion.ScreenSetup
import com.khumam.gbaduo.device.StickLights
import com.khumam.gbaduo.library.ui.Pixel
import com.khumam.gbaduo.library.ui.PixelBoxDrawable
import com.khumam.gbaduo.storage.GameSettings
import com.khumam.gbaduo.storage.GameSettingsKeys
import java.io.File

/**
 * Library > Game settings > Stick lights: the AYN Thor stick colour while this game plays, kept in its
 * `settings.json`. Opens on the second screen when there is one. Moving over a colour shows it on the sticks right
 * away; leaving the page gives the sticks back their AYN colour (the game's colour is applied when it plays).
 * Custom: red, green and blue rows changed with ◀ ▶ (or a tap), then "Use this colour".
 */
open class StickLightsActivity : PixelPage() {

    /** The game whose colour this is; null: the menu colour (Settings > Stick lights). */
    private var settings: GameSettings? = null
    private var current: Int? = null
    private val custom = intArrayOf(0x00, 0xFF, 0x40)
    private val channelSummaries = arrayOfNulls<TextView>(3)
    private var useCustomSummary: TextView? = null
    private var useCustomTile: View? = null
    private var palette: ColorPaletteView? = null
    /** The colour on the sticks right now (what Save keeps); starts as the one in use. */
    private var pending: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dir = intent.getStringExtra(EXTRA_GAME_DIR)
        settings = dir?.let { GameSettings(File(it, "settings.json")) }
        current = settings?.let { StickLights.parse(it.getString(GameSettingsKeys.STICK_LIGHTS)) } ?: if (dir == null) StickLights.menuColor(this) else null
        current?.let { custom[0] = it shr 16 and 255; custom[1] = it shr 8 and 255; custom[2] = it and 255 }
        pending = current

        page(
            getString(R.string.stick_lights_title),
            listOf(
                "▲ ▼" to getString(R.string.hint_choose),
                "◀ ▶" to getString(R.string.stick_lights_hint_adjust),
                "A" to getString(R.string.hint_pick),
                "B" to getString(R.string.hint_back),
            ),
        )
        if (popup) {
            val m = resources.displayMetrics
            window.setLayout((m.widthPixels * 0.82f).toInt(), (m.heightPixels * 0.88f).toInt())
            window.setGravity(android.view.Gravity.CENTER)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0.45f)
        }
        (intent.getStringExtra(EXTRA_TITLE) ?: if (dir == null) getString(R.string.stick_lights_menu) else null)?.let { title ->
            content.addView(hud(listOf(getString(R.string.stick_lights_title) to title)), spaced(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (!StickLights.available()) note(getString(R.string.stick_lights_no_thor))
        // Save: keeps whatever colour is on the sticks now (the one last moved over, mixed or picked).
        content.addView(button(getString(R.string.stick_lights_save), Pixel.YELLOW) { choose(pending) }, spaced(16))

        // The pause menu's pop-up starts on the palette (mix a colour while looking at the game and the other
        // screen); the settings page starts on the presets.
        var first: View? = null
        if (popup) first = paletteSection()
        val firstPreset = presetsSection()
        if (!popup) first = firstPreset
        if (!popup) paletteSection()
        val useCard = customSection()
        if (!popup && current != null && PRESETS.none { it.second == current }) first = useCard

        content.addView(button(getString(R.string.stick_lights_save), Pixel.YELLOW) { choose(pending) }, spaced(24))
        focusFirst(first ?: firstPreset)
    }

    /** True for the pause menu's pop-up ([StickLightsPopupActivity]). */
    protected open val popup: Boolean get() = false

    /** The presets; returns the card to start on (the one in use, else Off). */
    private fun presetsSection(): View {
        content.addView(label(getString(R.string.stick_lights_presets)), spaced(24))
        var first: View = colorCard(null, getString(R.string.stick_lights_off), Pixel.SCREEN)
        for ((name, rgb) in PRESETS) {
            val card = colorCard(rgb, getString(name), OPAQUE or rgb)
            if (rgb == current) first = card
        }
        return first
    }

    private fun paletteSection(): View {
        content.addView(label(getString(R.string.stick_lights_palette)), spaced(if (popup) 8 else 24))
        val paletteView = ColorPaletteView(this).apply {
            select(mixed())
            onPick = { rgb ->
                custom[0] = rgb shr 16 and 255; custom[1] = rgb shr 8 and 255; custom[2] = rgb and 255
                renderCustom(movePalette = false)
                preview(rgb)
            }
            setOnClickListener { choose(mixed()) }   // A uses it; a tap only moves the cursor
        }
        palette = paletteView
        previewOnFocus(paletteView) { mixed() }
        content.addView(paletteView, spaced(12))
        note(getString(R.string.stick_lights_palette_note), top = 8)
        return paletteView
    }

    private fun customSection(): View {
        content.addView(label(getString(R.string.stick_lights_custom)), spaced(24))
        val channelNames = intArrayOf(R.string.stick_red, R.string.stick_green, R.string.stick_blue)
        val channelTiles = intArrayOf(OPAQUE or 0xFF0000, OPAQUE or 0x00FF40, OPAQUE or 0x0040FF)
        for (i in 0..2) channelCard(i, getString(channelNames[i]), channelTiles[i])
        val (useCard, useSummary) = menuCard(R.drawable.ic_settings, OPAQUE or mixed(), getString(R.string.stick_lights_use_custom), StickLights.format(mixed())) {
            choose(mixed())
        }
        useCustomSummary = useSummary
        useCustomTile = (useCard as android.view.ViewGroup).getChildAt(0)
        previewOnFocus(useCard) { mixed() }
        renderCustom()
        return useCard
    }


    /** One colour of the list: its tile is the colour itself; the one in use says so. */
    private fun colorCard(rgb: Int?, name: String, tile: Int): View {
        val summary = when {
            rgb == null && current == null -> getString(R.string.stick_lights_in_use, getString(R.string.stick_lights_off_desc))
            rgb == null -> getString(R.string.stick_lights_off_desc)
            rgb == current -> getString(R.string.stick_lights_in_use, StickLights.format(rgb))
            else -> StickLights.format(rgb)
        }
        val (card, _) = menuCard(R.drawable.ic_settings, tile, name, summary) { choose(rgb) }
        previewOnFocus(card) { rgb }
        return card
    }

    /** A red, green or blue row of the custom colour: ◀ ▶ change it by 16, a tap or A by 32 (wrapping). */
    private fun channelCard(index: Int, name: String, tile: Int) {
        val (card, summary) = menuCard(R.drawable.ic_settings, tile, name, "") { step(index, 32, wrap = true) }
        channelSummaries[index] = summary
        previewOnFocus(card) { mixed() }
        card.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { step(index, -16, wrap = false); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { step(index, 16, wrap = false); true }
                else -> false
            }
        }
        renderCustom()
    }

    private fun step(index: Int, by: Int, wrap: Boolean) {
        val v = custom[index] + by
        custom[index] = when {
            wrap && v > 255 -> 0
            else -> v.coerceIn(0, 255)
        }
        renderCustom()
        preview(mixed())
    }

    private fun mixed(): Int = (custom[0] shl 16) or (custom[1] shl 8) or custom[2]

    private fun renderCustom(movePalette: Boolean = true) {
        if (movePalette) palette?.select(mixed())
        for (i in 0..2) channelSummaries[i]?.text = custom[i].toString()
        useCustomSummary?.text = if (mixed() == current) getString(R.string.stick_lights_in_use, StickLights.format(mixed())) else StickLights.format(mixed())
        useCustomTile?.background = PixelBoxDrawable(this, OPAQUE or mixed(), shadowDp = 0f, borderDp = 3f)
    }

    /** Shows a card's colour on the sticks while it has focus (keeps the card's own focus look). */
    private fun previewOnFocus(card: View, rgb: () -> Int?) {
        val own = card.onFocusChangeListener
        card.setOnFocusChangeListener { v, has ->
            own?.onFocusChange(v, has)
            if (has) preview(rgb())
        }
    }

    private fun preview(rgb: Int?) {
        pending = rgb
        StickLights.claim(this, this, rgb)   // null: the user's AYN colour
    }

    private fun choose(rgb: Int?) {
        val game = settings
        if (game != null) game.put(GameSettingsKeys.STICK_LIGHTS, rgb?.let(StickLights::format))
        else StickLights.setMenuColor(this, rgb)
        onChanged?.invoke()
        finish()
    }

    override fun onStop() {
        StickLights.release(this, this)   // back to the menu colour (a game's colour is used while it plays)
        super.onStop()
    }

    companion object {
        const val EXTRA_GAME_DIR = "game_dir"
        const val EXTRA_TITLE = "title"
        private const val OPAQUE = 0xFF000000.toInt()

        /** The preset colours (0xRRGGBB). */
        val PRESETS = listOf(
            R.string.stick_green to 0x00FF40, R.string.stick_red to 0xFF0000, R.string.stick_blue to 0x0040FF,
            R.string.stick_yellow to 0xFFD000, R.string.stick_orange to 0xFF7000, R.string.stick_purple to 0x9B30FF,
            R.string.stick_pink to 0xFF3090, R.string.stick_cyan to 0x00E0FF, R.string.stick_white to 0xFFFFFF,
        )

        /** Called after a colour is saved, so Game settings (on the other screen) shows it. */
        var onChanged: (() -> Unit)? = null

        /** The pause menu's pop-up for [gameDir], over the paused game on its own screen. */
        fun openPopup(from: Activity, gameDir: String, title: String?) {
            from.startActivity(
                Intent(from, StickLightsPopupActivity::class.java).putExtra(EXTRA_GAME_DIR, gameDir).putExtra(EXTRA_TITLE, title),
            )
        }

        /** Opens the page for [gameDir] (null: the menu colour), on the second screen when there is one. */
        fun open(from: Activity, gameDir: String?, title: String?) {
            val intent = Intent(from, StickLightsActivity::class.java)
                .putExtra(EXTRA_GAME_DIR, gameDir)
                .putExtra(EXTRA_TITLE, title)
            val here = runCatching { from.display?.displayId }.getOrNull() ?: 0
            val other = ScreenSetup.secondaryDisplayId(from)?.takeIf { it != here && ScreenSetup.isOn(from, it) }
            if (other == null) {
                from.startActivity(intent)
                return
            }
            runCatching {
                from.startActivity(
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
                    ActivityOptions.makeBasic().setLaunchDisplayId(other).toBundle(),
                )
            }.onFailure { from.startActivity(Intent(intent).setFlags(0)) }
        }
    }
}

/** The pause menu's Stick lights: the same page as a pop-up over the paused game (translucent theme), palette first. */
class StickLightsPopupActivity : StickLightsActivity() {
    override val popup: Boolean get() = true
}
