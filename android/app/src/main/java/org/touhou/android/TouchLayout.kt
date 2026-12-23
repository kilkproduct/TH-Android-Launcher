package org.touhou.android

/**
 * Per-button adjustments on top of [TouchBoard]'s own layout: where each button sits,
 * how big it is, how solid it is, and whether it is there at all.
 *
 * This is the part of the control options that [TouchBoard] must not hard-code. The
 * default layout is a considered thing -- a thumb-sized cluster in the corner, a d-pad
 * plus opposite it -- but no single layout fits every hand, every phone and every grip,
 * and the reference implementations the players ask for (`kauri-off/th08-rs`, and the
 * port menus of the Switch builds) all let a finger drag a button where it belongs.
 *
 * The model is deliberately a *delta*: an offset as a fraction of the board, a size
 * multiplier and an opacity multiplier, all relative to the default rectangle for that
 * button. That keeps three useful properties:
 *
 *  - the default is exactly the old behaviour, so nothing changes for a player who
 *    never opens the editor, and every existing geometry test still describes the
 *    layout that ships;
 *  - a later change to the default layout moves a player's customisations with it
 *    instead of leaving their buttons pinned to coordinates that no longer mean
 *    anything;
 *  - a stored layout from an older build, or one that names a button this build does
 *    not have, still parses: unknown names are dropped and missing ones fall back to
 *    the default.
 *
 * No Android type appears here, so the arithmetic is tested on the JVM.
 */
internal class TouchLayout private constructor(
    private val placements: Map<String, Placement>
) {

    /**
     * What the player changed about one button.
     *
     * [dx] and [dy] are fractions of the board's width and height, so a layout means
     * the same thing on a tablet and a phone. [scale] multiplies the button's diameter,
     * [opacity] multiplies its alpha on top of the global opacity setting, and
     * [visible] is whether the button is drawn and touchable at all -- hiding Focus or
     * Auto is a real preference for players who never use them.
     */
    internal data class Placement(
        val dx: Float = 0f,
        val dy: Float = 0f,
        val scale: Float = 1f,
        val opacity: Float = 1f,
        val visible: Boolean = true,
    ) {
        /** True when this placement would do nothing at all. */
        val isDefault: Boolean
            get() = dx == 0f && dy == 0f && scale == 1f && opacity == 1f && visible

        /** The same placement, made sane: finite, inside the ranges the editor offers. */
        fun sanitised(): Placement = Placement(
            dx = if (dx.isFinite()) dx.coerceIn(-0.5f, 0.5f) else 0f,
            dy = if (dy.isFinite()) dy.coerceIn(-0.5f, 0.5f) else 0f,
            scale = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else 1f,
            opacity = if (opacity.isFinite()) opacity.coerceIn(MIN_OPACITY, 1f) else 1f,
            visible = visible,
        )
    }

    companion object {
        /** The layout a player who has changed nothing gets. */
        val DEFAULT = TouchLayout(emptyMap())

        /** The range the editor offers, and the range a stored layout is clamped to. */
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 1.8f
        const val MIN_OPACITY = 0.25f

        /**
         * A floor for the diameter after scaling, as a fraction of the board's shorter
         * side. 0.10 is 40 dp on a 393 dp-tall phone: a button the editor may shrink
         * almost to nothing would be a button that cannot be pressed, which is a bug
         * report waiting to happen.
         */
        const val MIN_DIAMETER_FRACTION = 0.10f

        /**
         * Reads a stored layout.
         *
         * `SHOOT,0.01,-0.02,1.1,1,1;FOCUS,0,0,1,0.6,0` -- one entry per button that
         * was changed. Anything unreadable is treated as absent rather than as an
         * error: a settings file is not a place to fail a launch from.
         */
        fun parse(raw: String?): TouchLayout {
            if (raw.isNullOrBlank()) return DEFAULT
            val placements = LinkedHashMap<String, Placement>()
            for (entry in raw.split(';')) {
                if (entry.isBlank()) continue
                val fields = entry.split(',').map { it.trim() }
                if (fields.size != 6) continue
                val name = fields[0].uppercase()
                if (TouchBoard.allControls.none { it.name == name }) continue
                val placement = Placement(
                    dx = fields[1].toFloatOrNull() ?: continue,
                    dy = fields[2].toFloatOrNull() ?: continue,
                    scale = fields[3].toFloatOrNull() ?: continue,
                    opacity = fields[4].toFloatOrNull() ?: continue,
                    visible = when (fields[5]) {
                        "1", "true" -> true
                        "0", "false" -> false
                        else -> continue
                    },
                ).sanitised()
                if (!placement.isDefault) placements[name] = placement
            }
            return if (placements.isEmpty()) DEFAULT else TouchLayout(placements)
        }

        /**
         * The rectangle a button actually occupies: its default rectangle, moved,
         * resized about its own centre, and kept on the board.
         *
         * Clamping matters because the editor lets a finger drag a button to the edge;
         * a button half off the screen is unreachable and unlabelled. The margin keeps
         * it a hair inside so it stays drawable.
         */
        fun apply(
            base: FloatArray,
            placement: Placement,
            width: Float,
            height: Float,
        ): FloatArray {
            if (base.size < 4) return base
            val short = minOf(width, height)
            val centreX = (base[0] + base[2]) / 2f + placement.dx * width
            val centreY = (base[1] + base[3]) / 2f + placement.dy * height
            val baseDiameter = minOf(base[2] - base[0], base[3] - base[1])
            // The floor stops a button being shrunk below a pressable size; it never
            // grows one. A default layout on a small board is already as small as that
            // board allows, and forcing it up would overlap its neighbours -- which is
            // exactly what the d-pad did before the layout existed.
            val floor = minOf(baseDiameter, short * MIN_DIAMETER_FRACTION)
            val diameter = (baseDiameter * placement.scale)
                .coerceAtLeast(floor)
                .coerceAtMost(minOf(width, height))
            val margin = short * 0.004f
            var left = centreX - diameter / 2f
            var top = centreY - diameter / 2f
            val maxLeft = width - margin - diameter
            val maxTop = height - margin - diameter
            left = if (maxLeft < margin) margin else left.coerceIn(margin, maxLeft)
            top = if (maxTop < margin) margin else top.coerceIn(margin, maxTop)
            return floatArrayOf(left, top, left + diameter, top + diameter)
        }
    }

    /** What the player changed about [name], or nothing changed. */
    fun placementOf(name: String): Placement = placements[name.uppercase()] ?: Placement()

    /** True when a button is hidden. */
    fun isVisible(name: String): Boolean = placementOf(name).visible

    /** This layout with one button's placement replaced. */
    fun with(name: String, placement: Placement): TouchLayout {
        val key = name.uppercase()
        val next = LinkedHashMap(placements)
        val sane = placement.sanitised()
        if (sane.isDefault) next.remove(key) else next[key] = sane
        return if (next.isEmpty()) DEFAULT else TouchLayout(next)
    }

    /** True when nothing has been changed, which is what the settings screen shows. */
    val isDefault: Boolean get() = placements.isEmpty()

    /** Every button the player changed, in board order (shared board, then TH07.5's). */
    fun changedNames(): List<String> =
        TouchBoard.allControls.map { it.name }.filter { placements.containsKey(it) }

    /** The stored form; empty for the default layout. */
    fun serialize(): String {
        if (placements.isEmpty()) return ""
        return TouchBoard.allControls
            .mapNotNull { control -> placements[control.name]?.let { control.name to it } }
            .joinToString(";") { (name, placement) ->
                listOf(
                    name,
                    round(placement.dx),
                    round(placement.dy),
                    round(placement.scale),
                    round(placement.opacity),
                    if (placement.visible) "1" else "0",
                ).joinToString(",")
            }
    }

    /** Three decimals: a fraction of the board further than that is below a pixel. */
    private fun round(value: Float): String {
        // No String.format: its decimal separator follows the device locale, and a
        // stored layout has to read back the same in every language.
        val magnitude = kotlin.math.abs(kotlin.math.round(value * 1000f).toInt())
        val sign = if (value < 0f && magnitude != 0) "-" else ""
        val whole = magnitude / 1000
        val fraction = magnitude % 1000
        return if (fraction == 0) {
            "$sign$whole"
        } else {
            val digits = fraction.toString().padStart(3, '0').trimEnd('0')
            "$sign$whole.$digits"
        }
    }

    override fun equals(other: Any?): Boolean = other is TouchLayout && other.placements == placements

    override fun hashCode(): Int = placements.hashCode()
}
