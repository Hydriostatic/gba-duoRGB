package com.khumam.gbaduo.emu

/**
 * GBADuo RGB: lets Wide view show the NPCs and props that The Minish Cap only creates while they are near the 240x160
 * screen, instead of having them pop in at the frame's edge.
 *
 * Every such spawner asks `CheckRectOnScreen(x, y, w, h)` (asm/src/code_08001A7C.s: true while x is within w px of the
 * screen sideways and y within h px up or down), and the same test (or a bit it keeps) deletes the entity again once it
 * fails, so the margins never had them (zeldaret/tmc):
 *  - DelayedEntityLoadManager (src/manager/delayedEntityLoadManager.c), `CheckRectOnScreen(x, y, 0x18, 0x20)`: most
 *    town and village NPCs (and a few props). It clears the NPC's bit when the test fails and NPCUpdate (src/npc.c)
 *    deletes the NPC then.
 *  - HouseSignManager (src/manager/houseSignManager.c) and HouseSign (src/object/houseSign.c), both
 *    `CheckRectOnScreen(x, y, 0x10, 0x10)`: the manager spawns the sign, the sign deletes itself. Both are widened
 *    together or not at all (one alone would spawn and delete a sign every frame).
 *  - MinishSizedEntranceManager (src/manager/minishSizedEntranceManager.c), `CheckRectOnScreen(x, y, 4, 4)`: the
 *    Minish-sized crawlspace entrances; the manager's bit also deletes them (src/object/minishSizedEntrance.c).
 * While Wide view is on, the copy of the ROM in memory gets those two sizes plus the margins Wide view shows (the
 * ROM file is never changed), and the game's own values when it is off. Each check is found by pattern: `movs r2, #w`
 * and `movs r3, #h` before a `bl` to CheckRectOnScreen (its first nine instructions are checked), with exactly the
 * expected number of hits, else that check is left alone; any build works or nothing changes.
 * Never in hardcore mode. Applied a few seconds after the game starts, once RetroAchievements has hashed the ROM.
 */
object WideSpawnPatch {
    /** One kind of spawn check: its two sizes in the game, and how many calls with them the game has. */
    private class Kind(val origX: Int, val origY: Int, val hits: Int)

    private val KINDS = listOf(
        Kind(0x18, 0x20, 1), // DelayedEntityLoadManager
        Kind(0x10, 0x10, 2), // HouseSignManager + HouseSign
        Kind(0x04, 0x04, 1), // MinishSizedEntranceManager
    )

    /** `movs rN, #imm8` holds 255 at most. */
    private const val MAX_IMM = 0xFF

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun blTarget(rom: ByteArray, at: Int): Int? {
        if (at < 0 || at + 4 > rom.size) return null
        val hi = u16(rom, at)
        val lo = u16(rom, at + 2)
        if (hi and 0xF800 != 0xF000 || lo and 0xF800 != 0xF800) return null
        var off = ((hi and 0x7FF) shl 12) or ((lo and 0x7FF) shl 1)
        if (off and 0x400000 != 0) off -= 0x800000
        return at + 4 + off
    }

    // CheckRectOnScreen: push {r4-r6, lr}; ldr r4, =gRoomControls; ldrh r5, [r4, #0xa]; ldrh r6, [r4, #6];
    // subs r5, r5, r6; subs r5, r5, r2; subs r0, r0, r5; lsls r2, r2, #1; adds r2, #0xf0
    private val CHECK_RECT = intArrayOf(0xB570, -1, 0x8965, 0x88E6, 0x1BAD, 0x1AAD, 0x1B40, 0x0052, 0x32F0)

    private fun isCheckRectOnScreen(rom: ByteArray, fn: Int): Boolean {
        if (fn < 0 || fn + CHECK_RECT.size * 2 > rom.size) return false
        for (i in CHECK_RECT.indices) {
            val w = u16(rom, fn + i * 2)
            if (i == 1) {
                if (w and 0xFF00 != 0x4C00) return false
            } else if (w != CHECK_RECT[i]) return false
        }
        return true
    }

    /** One call's two `movs` immediates: [xAt] (r2, sideways) and [yAt] (r3, up/down), as ROM offsets. */
    data class Site(val xAt: Int, val yAt: Int, val origX: Int, val origY: Int)

    /** Every spawn check found in a ROM. */
    data class Spot(val sites: List<Site>)

    /** The calls of [kind]: a `movs r2, #origX`, the first `bl` within 16 bytes after it going to CheckRectOnScreen,
     *  and a `movs r3, #origY` in the 16 bytes before that `bl`. */
    private fun findKind(rom: ByteArray, kind: Kind): List<Site> {
        val movR2 = 0x2200 or kind.origX
        val movR3 = 0x2300 or kind.origY
        val hits = ArrayList<Site>()
        var i = 0
        while (i + 20 < rom.size) {
            if (u16(rom, i) == movR2) {
                var at = i + 2
                while (at < i + 18 && at + 4 <= rom.size) {
                    val t = blTarget(rom, at)
                    if (t == null) {
                        // no other write of r2 between the movs and the call (another `movs r2, #...`)
                        if (u16(rom, at) and 0xFF00 == 0x2200) break
                        at += 2
                        continue
                    }
                    if (isCheckRectOnScreen(rom, t)) {
                        var r3 = -1
                        for (p in maxOf(at - 16, 0) until at step 2) if (u16(rom, p) == movR3) r3 = p
                        if (r3 >= 0) hits.add(Site(i, r3, kind.origX, kind.origY))
                    }
                    break
                }
            }
            i += 2
        }
        return hits
    }

    /** The spawn checks in [rom] (The Minish Cap only); null when none is found exactly as expected. */
    fun find(rom: ByteArray, gameCode: String): Spot? {
        if (!gameCode.startsWith("BZM")) return null
        val sites = ArrayList<Site>()
        for (kind in KINDS) {
            val found = findKind(rom, kind)
            if (found.size == kind.hits) sites.addAll(found)
        }
        return if (sites.isEmpty()) null else Spot(sites)
    }

    /**
     * Each check widened by the margins Wide view shows: [marginX] px each side, [marginY] px above and below (0, 0: the
     * game's own values), through the running core.
     */
    fun set(spot: Spot, marginX: Int, marginY: Int) {
        for (s in spot.sites) {
            NativeCore.patchRom8(s.xAt, (s.origX + marginX.coerceAtLeast(0)).coerceAtMost(MAX_IMM))
            NativeCore.patchRom8(s.yAt, (s.origY + marginY.coerceAtLeast(0)).coerceAtMost(MAX_IMM))
        }
    }
}
