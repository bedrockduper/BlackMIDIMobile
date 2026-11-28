package com.bedrock.blackmidi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MidiNote(
    var pitch: Int,
    var startTick: Long,
    var duration: Long,
    var velocity: Int = 100,
    val channel: Int = 0,
    var isSelected: Boolean = false
)

enum class ToolMode {
    PENCIL,
    RIBBON,
    SELECT
}

class PianoRollView(context: Context) : View(context) {

    val notes = ArrayList<MidiNote>(100_000)
    private val clipboard = ArrayList<MidiNote>()

    var currentTool = ToolMode.RIBBON
    var currentVelocity = 100
    var snapTicks = 30L
    var ribbonDensity = 15L

    // Camera & zoom
    var scrollX = 0f
    var scrollY = 1200f
    var pixelsPerTick = 0.25f
    var keyHeight = 24f

    // Active drawing state
    private var activeNote: MidiNote? = null
    private var lastTouchTick = -1L
    private var lastTouchPitch = -1

    // Selection & drag-to-move state
    private var isSelecting = false
    private var isMovingSelection = false
    private var selectStartX = 0f
    private var selectStartY = 0f
    private var selectCurrentX = 0f
    private var selectCurrentY = 0f
    private var dragLastTick = 0L
    private var dragLastPitch = 0

    // Two-finger pan & pinch zoom state
    private var isTwoFingerGesture = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val focusX = detector.focusX
                val tickAtFocus = (scrollX + focusX) / pixelsPerTick

                pixelsPerTick = (pixelsPerTick * detector.scaleFactor).coerceIn(0.02f, 4.0f)
                scrollX = max(0f, tickAtFocus * pixelsPerTick - focusX)
                invalidate()
                return true
            }
        }
    )

    // Paints
    private val bgPaint = Paint().apply { color = Color.parseColor("#1E1E24") }
    private val blackKeyRowPaint = Paint().apply { color = Color.parseColor("#16161B") }
    private val gridLinePaint = Paint().apply {
        color = Color.parseColor("#2E2E38")
        strokeWidth = 2f
    }
    private val noteFillPaint = Paint().apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }
    private val selectedNoteFillPaint = Paint().apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val noteBorderPaint = Paint().apply {
        color = Color.parseColor("#0284C7")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val marqueeFillPaint = Paint().apply {
        color = Color.argb(55, 245, 158, 11)
        style = Paint.Style.FILL
    }
    private val marqueeBorderPaint = Paint().apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val hudBgPaint = Paint().apply {
        color = Color.argb(200, 15, 15, 20)
        style = Paint.Style.FILL
    }
    private val hudTextPaint = Paint().apply {
        color = Color.parseColor("#4ADE80")
        textSize = 38f
        isAntiAlias = true
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val firstPitch = max(0, 127 - ((scrollY + height) / keyHeight).toInt())
        val lastPitch = min(127, 127 - (scrollY / keyHeight).toInt())

        for (pitch in firstPitch..lastPitch) {
            val top = (127 - pitch) * keyHeight - scrollY
            if (isBlackKey(pitch)) {
                canvas.drawRect(0f, top, width.toFloat(), top + keyHeight, blackKeyRowPaint)
            }
            canvas.drawLine(0f, top + keyHeight, width.toFloat(), top + keyHeight, gridLinePaint)
        }

        val minVisibleTick = (scrollX / pixelsPerTick).toLong()
        val maxVisibleTick = ((scrollX + width) / pixelsPerTick).toLong()
        var selectedCount = 0

        for (i in 0 until notes.size) {
            val n = notes[i]
            if (n.isSelected) selectedCount++
            if (n.startTick + n.duration < minVisibleTick || n.startTick > maxVisibleTick) continue
            if (n.pitch < firstPitch || n.pitch > lastPitch) continue

            val left = n.startTick * pixelsPerTick - scrollX
            val right = max(left + 4f, (n.startTick + n.duration) * pixelsPerTick - scrollX)
            val top = (127 - n.pitch) * keyHeight - scrollY + 1f
            val bottom = top + keyHeight - 2f

            // Scale brightness slightly by velocity (FL Studio Mobile visual feedback)
            val alpha = (95 + (n.velocity * 160 / 127)).coerceIn(95, 255)
            val fill = if (n.isSelected) selectedNoteFillPaint else noteFillPaint
            fill.alpha = alpha

            canvas.drawRect(left, top, right, bottom, fill)
            if (right - left > 6f) {
                canvas.drawRect(left, top, right, bottom, noteBorderPaint)
            }
        }

        if (isSelecting) {
            val rect = RectF(
                min(selectStartX, selectCurrentX),
                min(selectStartY, selectCurrentY),
                max(selectStartX, selectCurrentX),
                max(selectStartY, selectCurrentY)
            )
            canvas.drawRect(rect, marqueeFillPaint)
            canvas.drawRect(rect, marqueeBorderPaint)
        }

        val fmt = NumberFormat.getIntegerInstance()
        val selText = if (selectedCount > 0) " (${fmt.format(selectedCount)} sel)" else ""
        val hudLabel = "Notes: ${fmt.format(notes.size)}$selText | Vel: $currentVelocity | ${currentTool.name}"
        val textWidth = hudTextPaint.measureText(hudLabel)
        canvas.drawRoundRect(24f, 24f, textWidth + 68f, 98f, 16f, 16f, hudBgPaint)
        canvas.drawText(hudLabel, 46f, 72f, hudTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)

        // Handle 2-finger pan + pinch-zoom without drawing notes
        if (event.pointerCount >= 2) {
            activeNote = null
            isSelecting = false
            isMovingSelection = false
            lastTouchTick = -1L

            val focusX = (event.getX(0) + event.getX(1)) * 0.5f
            val focusY = (event.getY(0) + event.getY(1)) * 0.5f

            if (!isTwoFingerGesture) {
                isTwoFingerGesture = true
                lastPanFocusX = focusX
                lastPanFocusY = focusY
            } else if (!scaleDetector.isInProgress) {
                val dx = focusX - lastPanFocusX
                val dy = focusY - lastPanFocusY
                scrollX = max(0f, scrollX - dx)
                val maxScrollY = max(0f, 128 * keyHeight - height)
                scrollY = (scrollY - dy).coerceIn(0f, maxScrollY)
                lastPanFocusX = focusX
                lastPanFocusY = focusY
                invalidate()
            }
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            isTwoFingerGesture = false
        }
        if (isTwoFingerGesture) return true

        val tick = max(0L, ((event.x + scrollX) / pixelsPerTick).toLong())
        val pitch = (127 - ((event.y + scrollY) / keyHeight).toInt()).coerceIn(0, 127)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val snappedTick = (tick / snapTicks) * snapTicks
                when (currentTool) {
                    ToolMode.PENCIL -> {
                        clearSelection()
                        val note = MidiNote(pitch, snappedTick, snapTicks, currentVelocity)
                        notes.add(note)
                        activeNote = note
                    }
                    ToolMode.RIBBON -> {
                        clearSelection()
                        addRibbonSegment(snappedTick, pitch, snappedTick, pitch)
                        lastTouchTick = snappedTick
                        lastTouchPitch = pitch
                    }
                    ToolMode.SELECT -> {
                        val hitSelected = notes.any {
                            it.isSelected && it.pitch == pitch &&
                                tick in it.startTick..(it.startTick + it.duration)
                        }
                        if (hitSelected) {
                            // Start dragging existing selection
                            isMovingSelection = true
                            dragLastTick = snappedTick
                            dragLastPitch = pitch
                        } else {
                            // Start new marquee selection box
                            clearSelection()
                            isSelecting = true
                            selectStartX = event.x
                            selectStartY = event.y
                            selectCurrentX = event.x
                            selectCurrentY = event.y
                        }
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (currentTool) {
                    ToolMode.PENCIL -> {
                        activeNote?.let { note ->
                            val newEnd = max(note.startTick + snapTicks, (tick / snapTicks) * snapTicks)
                            
