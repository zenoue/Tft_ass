package com.tftass.app.vision

import android.content.Context
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A point in normalised frame coordinates (0..1 of the landscape capture). */
data class Pt(val x: Float, val y: Float)

/** One place a unit can stand: a board hex (row 1..4, col 1..7) or a bench slot (col 1..9). */
data class Slot(val area: String, val row: Int, val col: Int, val center: Pt, val spacing: Float) {
    val id get() = if (area == AREA_BOARD) "b${row}${col}" else "w$col"

    /**
     * Crop around the unit: units stand on the slot centre and extend upward, so the box is
     * shifted up. Sizes are relative to the distance between neighbouring slots.
     */
    fun cropRect(frameW: Int, frameH: Int): Rect {
        val s = spacing * frameW
        val cx = center.x * frameW
        val cy = center.y * frameH - s * 0.35f
        val w = s * 1.1f
        val h = s * 1.3f
        return Rect(
            (cx - w / 2).roundToInt().coerceIn(0, frameW - 1),
            (cy - h / 2).roundToInt().coerceIn(0, frameH - 1),
            (cx + w / 2).roundToInt().coerceIn(1, frameW),
            (cy + h / 2).roundToInt().coerceIn(1, frameH),
        )
    }

    companion object {
        const val AREA_BOARD = "board"
        const val AREA_BENCH = "bench"
    }
}

/**
 * Where the player's own board and bench are on screen.
 * [rows]: for each of the 4 board rows (row 1 = nearest to the opponent, row 4 = nearest to the
 * player), the centres of its leftmost and rightmost hex. [bench]: centres of bench slots 1 and 9.
 * Hexes in between are interpolated linearly, which follows the camera perspective row by row.
 */
data class BoardLayout(val rows: List<Pair<Pt, Pt>>, val bench: Pair<Pt, Pt>) {

    fun slots(): List<Slot> = boardSlots() + benchSlots()

    fun boardSlots(): List<Slot> = rows.flatMapIndexed { r, (l, rt) ->
        val spacing = hypot(rt.x - l.x, rt.y - l.y) / (BOARD_COLS - 1)
        (0 until BOARD_COLS).map { c -> Slot(Slot.AREA_BOARD, r + 1, c + 1, lerp(l, rt, c / (BOARD_COLS - 1f)), spacing) }
    }

    fun benchSlots(): List<Slot> {
        val (a, b) = bench
        val spacing = hypot(b.x - a.x, b.y - a.y) / (BENCH_SLOTS - 1)
        return (0 until BENCH_SLOTS).map { i -> Slot(Slot.AREA_BENCH, 0, i + 1, lerp(a, b, i / (BENCH_SLOTS - 1f)), spacing) }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("rows", JSONArray().apply { rows.forEach { (l, r) -> put(JSONArray().put(pt(l)).put(pt(r))) } })
        .put("bench", JSONArray().put(pt(bench.first)).put(pt(bench.second)))

    companion object {
        const val BOARD_ROWS = 4
        const val BOARD_COLS = 7
        const val BENCH_SLOTS = 9
        /** Taps needed in the calibration UI: 2 per board row + 2 for the bench. */
        const val CALIBRATION_POINTS = BOARD_ROWS * 2 + 2

        private fun lerp(a: Pt, b: Pt, t: Float) = Pt(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        private fun pt(p: Pt) = JSONArray().put(p.x.toDouble()).put(p.y.toDouble())
        private fun pt(a: JSONArray) = Pt(a.getDouble(0).toFloat(), a.getDouble(1).toFloat()).also {
            require(it.x in 0f..1f && it.y in 0f..1f) { "coordinates must be normalised to 0..1" }
        }

        /** Points in the calibration tap order: row1 L, row1 R, ..., row4 L, row4 R, bench 1, bench 9. */
        fun fromPoints(p: List<Pt>): BoardLayout {
            require(p.size == CALIBRATION_POINTS)
            return BoardLayout((0 until BOARD_ROWS).map { p[it * 2] to p[it * 2 + 1] }, p[8] to p[9])
        }

        fun fromJson(o: JSONObject): BoardLayout {
            val rows = o.getJSONArray("rows")
            require(rows.length() == BOARD_ROWS) { "rows must have $BOARD_ROWS entries" }
            val bench = o.getJSONArray("bench")
            return BoardLayout(
                (0 until BOARD_ROWS).map { rows.getJSONArray(it).let { r -> pt(r.getJSONArray(0)) to pt(r.getJSONArray(1)) } },
                pt(bench.getJSONArray(0)) to pt(bench.getJSONArray(1)),
            )
        }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("tft_layout", Context.MODE_PRIVATE)

        fun load(ctx: Context): BoardLayout? =
            prefs(ctx).getString("layout", null)?.let { runCatching { fromJson(JSONObject(it)) }.getOrNull() }

        fun save(ctx: Context, l: BoardLayout) {
            prefs(ctx).edit().putString("layout", l.toJson().toString()).apply()
        }
    }
}
