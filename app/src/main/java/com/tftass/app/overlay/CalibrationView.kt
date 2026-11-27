package com.tftass.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.tftass.app.vision.BoardLayout
import com.tftass.app.vision.Pt

/**
 * Full-screen transparent view for calibrating the board: the player taps the centres of the
 * leftmost and rightmost hex of each board row, then bench slots 1 and 9. Points are normalised to
 * the screen size given by [screen] (same frame as the capture). Afterwards every slot centre is
 * drawn so the player can check the grid before saving.
 */
@SuppressLint("ViewConstructor")
class CalibrationView(
    context: Context,
    private val screen: () -> Pair<Int, Int>,
    private val onStep: (String) -> Unit,
) : View(context) {

    val points = mutableListOf<Pt>()
    var preview: BoardLayout? = null
        private set

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 170, 110) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(91, 192, 190)
    }

    init { setBackgroundColor(Color.argb(40, 0, 0, 0)); onStep(instruction()) }

    fun instruction(): String {
        val i = points.size
        return when {
            i < 8 -> "Chạm vào TÂM ô ${if (i % 2 == 0) "NGOÀI CÙNG BÊN TRÁI" else "NGOÀI CÙNG BÊN PHẢI"} của hàng ${i / 2 + 1} " +
                "(hàng 1 = gần đối thủ nhất, hàng 4 = gần huynh nhất)"
            i == 8 -> "Chạm vào tâm ô chờ ĐẦU TIÊN (bên trái) của sàn chờ"
            i == 9 -> "Chạm vào tâm ô chờ CUỐI CÙNG (ô thứ 9, bên phải)"
            else -> "Kiểm tra các điểm, rồi bấm Lưu (hoặc Lùi để sửa)"
        }
    }

    fun undo() {
        if (points.isNotEmpty()) points.removeAt(points.lastIndex)
        preview = null
        onStep(instruction()); invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action != MotionEvent.ACTION_UP || points.size >= BoardLayout.CALIBRATION_POINTS) return true
        val (w, h) = screen()
        points.add(Pt((e.rawX / w).coerceIn(0f, 1f), (e.rawY / h).coerceIn(0f, 1f)))
        if (points.size == BoardLayout.CALIBRATION_POINTS) preview = BoardLayout.fromPoints(points)
        onStep(instruction()); invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val (w, h) = screen()
        val loc = IntArray(2).also { getLocationOnScreen(it) }
        fun x(p: Pt) = p.x * w - loc[0]
        fun y(p: Pt) = p.y * h - loc[1]
        points.forEach { c.drawCircle(x(it), y(it), 9f, dot) }
        preview?.slots()?.forEach { s ->
            c.drawCircle(x(s.center), y(s.center), s.spacing * w * 0.35f, ring)
            val r = s.cropRect(w, h)
            c.drawRect(r.left - loc[0].toFloat(), r.top - loc[1].toFloat(), r.right - loc[0].toFloat(), r.bottom - loc[1].toFloat(), ring)
        }
    }
}
