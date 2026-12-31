package com.khumam.gbaduo.emu

/**
 * GBADuo RGB: lets Wide view show NPCs in its margins instead of having them pop in at the frame's edge.
 *
 * The Minish Cap (BZM*) only spawns the NPCs a room places through its DelayedEntityLoadManager while their box is on
 * the 240x160 screen, and deletes them as soon as they leave it (zeldaret/tmc src/manager/delayedEntityLoadManager.c:
 * `CheckRectOnScreen(x, y, 0x18, 0x20)`): the margins never have them. With Wide view on, the copy of the ROM in memory
 * gets a bigger box while Wide view is on, and the game's own back when it is off (the ROM file is never changed): the two `movs` before that one call are found by pattern (the call
 * must go to CheckRectOnScreen, whose first nine instructions are checked), so any build works or nothing changes.
 * Never in hardcore mode. Applied a few seconds after the game starts, once RetroAchievements has hashed the ROM.
 */
object WideSpawnPatch {
    private const val ORIG_X = 0x18
    private const val ORIG_Y = 0x20
    const val WIDE_X = 104      // px beyond each side of the screen: covers Wide (up to 80) and XL
    const val WIDE_Y = 80

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun blTarget(rom: ByteArray, at: Int): Int? {
        if (at + 4 > rom.size) return null
        val hi = u16(rom, at)
        val lo = u16(rom, at + 2)
        if (hi and 0xF800 != 0xF000 || lo and 0xF800 != 0xF800) return null
        var off = ((hi and 0x7FF) shl 12) or ((lo and 0x7FF) shl 1)
        if (off and 0x400000 != 0) off -= 0x800000
        return at + 4 + off
    }

    private val CHECK_RECT = intArrayOf(0xB570, -1, 0x8965, 0x88E6, 0x1BAD, 0x1AAD, 0x1B40, 0x0052, 0x32F0)

    private fun isCheckRectOnScreen(rom: ByteArray, fn: Int): Boolean {
        if (fn < 0 || fn + 18 > rom.size) return false
        for (i in CHECK_RECT.indices) {
            val w = u16(rom, fn + i * 2)
            if (i == 1) { if (w and 0xFF00 != 0x4C00) return false } else if (w != CHECK_RECT[i]) return false
        }
        return true
    }

    /** Where the spawn check's two sizes are in [rom] (The Minish Cap only), or null. */
    fun find(rom: ByteArray, gameCode: String): Spot? {
        if (!gameCode.startsWith("BZM")) return null
        val hits = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i + 20 < rom.size) {
            if (rom[i] == ORIG_X.toByte() && rom[i + 1] == 0x22.toByte()) {
                for (at in i + 2 until minOf(i + 18, rom.size - 4) step 2) {
                    val t = blTarget(rom, at) ?: continue
                    if (isCheckRectOnScreen(rom, t)) {
                        var r3 = -1
                        for (p in maxOf(at - 16, 0) until at step 2) if (u16(rom, p) == (0x2300 or ORIG_Y)) r3 = p
                        if (r3 >= 0) hits.add(i to r3)
                    }
                    break
                }
            }
            i += 2
        }
        return if (hits.size == 1) Spot(hits[0].first, hits[0].second) else null
    }

    /** The two `movs` immediates: [xAt] (r2, sideways) and [yAt] (r3, up/down), as ROM offsets. */
    data class Spot(val xAt: Int, val yAt: Int)

    /** Wide sizes on ([wide]) or the game's own back, through the running core. */
    fun set(spot: Spot, wide: Boolean) {
        NativeCore.patchRom8(spot.xAt, if (wide) WIDE_X else ORIG_X)
        NativeCore.patchRom8(spot.yAt, if (wide) WIDE_Y else ORIG_Y)
    }
}
