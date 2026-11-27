package com.tftass.app.vision

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject

/** Runs the classifier over every board hex and bench slot of one frame. */
object BoardRecognizer {
    /** Below this confidence a slot is reported as "unknown" (with the model's best guess). */
    const val MIN_CONFIDENCE = 0.55f

    fun crops(frame: Bitmap, layout: BoardLayout): List<Pair<Slot, Bitmap>> =
        layout.slots().map { s ->
            val r = s.cropRect(frame.width, frame.height)
            s to Bitmap.createBitmap(frame, r.left, r.top, r.width().coerceAtLeast(1), r.height().coerceAtLeast(1))
        }

    fun recognize(frame: Bitmap, layout: BoardLayout, model: UnitClassifier): JSONObject {
        val started = System.currentTimeMillis()
        val board = JSONArray()
        val bench = JSONArray()
        for ((slot, crop) in crops(frame, layout)) {
            val res = model.classify(crop)
            if (res.label == EMPTY && res.confidence >= MIN_CONFIDENCE) continue
            val (unit, stars) = splitStars(res.label)
            val o = JSONObject()
                .put("slot", slot.id)
                .put("unit", if (res.confidence >= MIN_CONFIDENCE) unit else "unknown")
                .put("conf", Math.round(res.confidence * 100) / 100.0)
            if (res.confidence < MIN_CONFIDENCE) o.put("guess", res.label)
            if (stars != null) o.put("stars", stars)
            if (slot.area == Slot.AREA_BOARD) board.put(o.put("row", slot.row).put("col", slot.col))
            else bench.put(o.put("col", slot.col))
        }
        return JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("frame", JSONArray().put(frame.width).put(frame.height))
            .put("model", model.version)
            .put("ms", System.currentTimeMillis() - started)
            .put("board", board)
            .put("bench", bench)
            .put("note", "board row 1 = nearest the opponent, row 4 = nearest the player; col 1 = left. bench col 1..9 left to right.")
    }

    const val EMPTY = "empty"

    private fun splitStars(label: String): Pair<String, Int?> {
        val m = Regex("^(.*)_([123])$").find(label) ?: return label to null
        return m.groupValues[1] to m.groupValues[2].toInt()
    }
}
