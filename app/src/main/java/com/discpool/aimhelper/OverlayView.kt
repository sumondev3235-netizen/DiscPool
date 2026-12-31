package com.discpool.aimhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * Immutable snapshot drawn by [OverlayView] on the main UI thread.
 */
data class OverlayState(
    val active: Boolean = false,
    val detection: DetectionResult? = null,
    val shot: ShotInfo? = null,
    val segments: List<Segment> = emptyList(),
    val fps: Double = 0.0,
    val statusText: String = "Auto Aim OFF"
) {
    companion object {
        val EMPTY = OverlayState(active = false)
    }
}

/**
 * Transparent, click-through Canvas overlay rendered on top of Carrom Disc Pool.
 * Touches pass directly through to the game because WindowManager sets
 * FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE.
 */
class OverlayView(context: Context) : View(context) {

    @Volatile
    private var state: OverlayState = OverlayState.EMPTY

    private val trajectoryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_TRAJECTORY)
        strokeWidth = 7f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val strikerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_STRIKER)
        strokeWidth = 5f
        style = Paint.Style.STROKE
    }

    private val whitePuckPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_WHITE_PUCK)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val blackPuckPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_BLACK_PUCK)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_POCKET)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val boardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_BOARD)
        strokeWidth = 3f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val targetPuckPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }

    private val targetPocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_TRAJECTORY) // #00FF88
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }

    init {
        isClickable = false
        isFocusable = false
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88000000")
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(Config.COLOR_HUD_TEXT)
        textSize = 32f
        typeface = Typeface.MONOSPACE
    }

    /** Push a new drawing state from any thread and request a redraw. */
    fun updateState(newState: OverlayState) {
        state = newState
        postInvalidate()
    }

    /** Clear all rendered guidelines immediately. */
    fun clear() {
        updateState(OverlayState.EMPTY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val snap = state
        if (!snap.active) return

        val det = snap.detection
        if (det != null) {
            if (Config.SHOW_DEBUG_DETECTIONS) {
                val br = det.boardRect
                canvas.drawRect(
                    br.left.toFloat(),
                    br.top.toFloat(),
                    br.right.toFloat(),
                    br.bottom.toFloat(),
                    boardPaint
                )
                for (p in det.pockets) {
                    canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), p.r.toFloat(), pocketPaint)
                }
                for (w in det.whitePucks) {
                    canvas.drawCircle(w.x.toFloat(), w.y.toFloat(), w.r.toFloat(), whitePuckPaint)
                }
                for (b in det.blackPucks) {
                    canvas.drawCircle(b.x.toFloat(), b.y.toFloat(), b.r.toFloat(), blackPuckPaint)
                }
            }

            det.striker?.let { s ->
                canvas.drawCircle(s.x.toFloat(), s.y.toFloat(), s.r.toFloat(), strikerPaint)
            }
        }

        // Highlight auto-selected target puck, pocket, and striker ghost contact point.
        snap.shot?.let { shot ->
            canvas.drawCircle(
                shot.targetPuck.x.toFloat(),
                shot.targetPuck.y.toFloat(),
                (shot.targetPuck.r + 6.0).toFloat(),
                targetPuckPaint
            )
            canvas.drawCircle(
                shot.targetPocket.x.toFloat(),
                shot.targetPocket.y.toFloat(),
                (shot.targetPocket.r + 8.0).toFloat(),
                targetPocketPaint
            )
            canvas.drawCircle(
                shot.ghostPoint.x.toFloat(),
                shot.ghostPoint.y.toFloat(),
                14f,
                ghostPaint
            )
        }

        // Draw bright #00FF88 predicted trajectory segments.
        for (seg in snap.segments) {
            canvas.drawLine(
                seg.start.x.toFloat(),
                seg.start.y.toFloat(),
                seg.end.x.toFloat(),
                seg.end.y.toFloat(),
                trajectoryPaint
            )
        }

        // Compact status banner near the top-left of the screen.
        val label = String.format("Auto Aim | %.1f FPS | %s", snap.fps, snap.statusText)
        val textW = hudTextPaint.measureText(label)
        val boxRect = RectF(24f, 110f, 48f + textW, 170f)
        canvas.drawRoundRect(boxRect, 14f, 14f, hudBgPaint)
        canvas.drawText(label, 36f, 150f, hudTextPaint)
    }
}
