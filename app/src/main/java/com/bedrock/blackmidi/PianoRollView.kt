package com.bedrock.blackmidi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MidiNote(
    val pitch: Int,
    var startTick: Long,
    var duration: Long,
    val velocity: Int = 100,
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

    var currentTool = ToolMode.RIBBON
    var snapTicks = 30L
    var ribbonDensity = 15L

    var scrollX = 0f
    var scrollY = 1200f
    var pixelsPerTick = 0.25f
    var keyHeight = 24f

    private var activeNote: MidiNote? = null
    private var lastTouchTick = -1L
    private var lastTouchPitch = -1

    // Selection marquee state
    private var isSelecting = false
    private var selectStartX = 0f
    private var selectStartY = 0f
    private var selectCurrentX = 0f
    private var selectCurrentY = 0f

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
        color = Color.parseColor("#F59E0B") // Domino-style orange/gold highlight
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
        textSize = 42f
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

            val fill = if (n.isSelected) selectedNoteFillPaint else noteFillPaint
            canvas.drawRect(left, top, right, bottom, fill)
            if (right - left > 6f) {
                canvas.drawRect(left, top, right, bottom, noteBorderPaint)
            }
        }

        // Draw active marquee selection box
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

        // HUD with total notes + selected count
        val fmt = NumberFormat.getIntegerInstance()
        val selText = if (selectedCount > 0) " (${fmt.format(selectedCount)} sel)" else ""
        val hudLabel = "Notes: ${fmt.format(notes.size)}$selText  |  Tool: ${currentTool.name}"
        val textWidth = hudTextPaint.measureText(hudLabel)
        canvas.drawRoundRect(24f, 24f, textWidth + 72f, 104f, 16f, 16f, hudBgPaint)
        canvas.drawText(hudLabel, 48f, 78f, hudTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tick = max(0L, ((event.x + scrollX) / pixelsPerTick).toLong())
        val pitch = (127 - ((event.y + scrollY) / keyHeight).toInt()).coerceIn(0, 127)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val snappedTick = (tick / snapTicks) * snapTicks
                when (currentTool) {
                    ToolMode.PENCIL -> {
                        clearSelection()
                        val note = MidiNote(pitch, snappedTick, snapTicks)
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
                        clearSelection()
                        isSelecting = true
                        selectStartX = event.x
                        selectStartY = event.y
                        selectCurrentX = event.x
                        selectCurrentY = event.y
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (currentTool) {
                    ToolMode.PENCIL -> {
                        activeNote?.let { note ->
                            val newEnd = max(note.startTick + snapTicks, ((tick / snapTicks) * snapTicks))
                            note.duration = newEnd - note.startTick
                        }
                    }
                    ToolMode.RIBBON -> {
                        if (lastTouchTick >= 0) {
                            val currentTick = (tick / ribbonDensity) * ribbonDensity
                            addRibbonSegment(lastTouchTick, lastTouchPitch, currentTick, pitch)
                            lastTouchTick = currentTick
                            lastTouchPitch = pitch
                        }
                    }
                    ToolMode.SELECT -> {
                        if (isSelecting) {
                            selectCurrentX = event.x
                            selectCurrentY = event.y
                            updateMarqueeSelection()
                        }
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeNote = null
                lastTouchTick = -1L
                lastTouchPitch = -1
                isSelecting = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateMarqueeSelection() {
        val leftX = min(selectStartX, selectCurrentX)
        val rightX = max(selectStartX, selectCurrentX)
        val topY = min(selectStartY, selectCurrentY)
        val bottomY = max(selectStartY, selectCurrentY)

        val minTick = max(0L, ((leftX + scrollX) / pixelsPerTick).toLong())
        val maxTick = max(0L, ((rightX + scrollX) / pixelsPerTick).toLong())
        val maxPitch = (127 - ((topY + scrollY) / keyHeight).toInt()).coerceIn(0, 127)
        val minPitch = (127 - ((bottomY + scrollY) / keyHeight).toInt()).coerceIn(0, 127)

        for (i in 0 until notes.size) {
            val n = notes[i]
            val overlapsTime = (n.startTick + n.duration) >= minTick && n.startTick <= maxTick
            val overlapsPitch = n.pitch in minPitch..maxPitch
            n.isSelected = overlapsTime && overlapsPitch
        }
    }

    fun clearSelection() {
        for (i in 0 until notes.size) {
            notes[i].isSelected = false
        }
    }

    fun deleteSelected() {
        notes.removeAll { it.isSelected }
        invalidate()
    }

    private fun addRibbonSegment(t0: Long, p0: Int, t1: Long, p1: Int) {
        val dt = abs(t1 - t0)
        val dp = abs(p1 - p0)
        val steps = max(1L, max(dt / ribbonDensity, dp.toLong()))

        for (step in 0..steps) {
            val ratio = step.toFloat() / steps.toFloat()
            val interpTick = t0 + ((t1 - t0) * ratio).toLong()
            val interpPitch = (p0 + (p1 - p0) * ratio).roundToInt().coerceIn(0, 127)
            notes.add(MidiNote(interpPitch, interpTick, ribbonDensity))
        }
    }

    private fun isBlackKey(pitch: Int): Boolean {
        return when (pitch % 12) {
            1, 3, 6, 8, 10 -> true
            else -> false
        }
    }
}
