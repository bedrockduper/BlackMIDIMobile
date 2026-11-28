package com.bedrock.blackmidi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MidiNote(
    val pitch: Int,       // 0..127
    var startTick: Long,  // MIDI tick position
    var duration: Long,   // Length in ticks
    val velocity: Int = 100,
    val channel: Int = 0
)

enum class ToolMode {
    PENCIL, // Standard Domino note placement & stretching
    RIBBON  // Freehand curvy note art generator
}

class PianoRollView(context: Context) : View(context) {

    // Core Black MIDI note storage
    val notes = ArrayList<MidiNote>(100_000)

    var currentTool = ToolMode.RIBBON
    var snapTicks = 30L           // Grid quantization (smaller = smoother ribbons)
    var ribbonDensity = 15L       // Tick step between ribbon notes

    // Viewport camera & zoom
    var scrollX = 0f
    var scrollY = 1200f           // Start near Middle C (C4 = 60)
    var pixelsPerTick = 0.25f
    var keyHeight = 24f

    // Active drag tracking
    private var activeNote: MidiNote? = null
    private var lastTouchTick = -1L
    private var lastTouchPitch = -1

    // Domino-inspired paints
    private val bgPaint = Paint().apply { color = Color.parseColor("#1E1E24") }
    private val blackKeyRowPaint = Paint().apply { color = Color.parseColor("#16161B") }
    private val gridLinePaint = Paint().apply {
        color = Color.parseColor("#2E2E38")
        strokeWidth = 2f
    }
    private val noteFillPaint = Paint().apply {
        color = Color.parseColor("#38BDF8") // Domino cyan-blue note body
        style = Paint.Style.FILL
    }
    private val noteBorderPaint = Paint().apply {
        color = Color.parseColor("#0284C7")
        style = Paint.Style.STROKE
        strokeWidth = 2f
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

        // 1. Draw piano roll horizontal rows (highlighting black-key rows like Domino)
        val firstPitch = max(0, 127 - ((scrollY + height) / keyHeight).toInt())
        val lastPitch = min(127, 127 - (scrollY / keyHeight).toInt())

        for (pitch in firstPitch..lastPitch) {
            val top = (127 - pitch) * keyHeight - scrollY
            if (isBlackKey(pitch)) {
                canvas.drawRect(0f, top, width.toFloat(), top + keyHeight, blackKeyRowPaint)
            }
            canvas.drawLine(0f, top + keyHeight, width.toFloat(), top + keyHeight, gridLinePaint)
        }

        // 2. Viewport culling: only render notes visible on screen
        val minVisibleTick = (scrollX / pixelsPerTick).toLong()
        val maxVisibleTick = ((scrollX + width) / pixelsPerTick).toLong()

        for (i in 0 until notes.size) {
            val n = notes[i]
            if (n.startTick + n.duration < minVisibleTick || n.startTick > maxVisibleTick) continue
            if (n.pitch < firstPitch || n.pitch > lastPitch) continue

            val left = n.startTick * pixelsPerTick - scrollX
            val right = max(left + 4f, (n.startTick + n.duration) * pixelsPerTick - scrollX)
            val top = (127 - n.pitch) * keyHeight - scrollY + 1f
            val bottom = top + keyHeight - 2f

            canvas.drawRect(left, top, right, bottom, noteFillPaint)
            if (right - left > 6f) {
                canvas.drawRect(left, top, right, bottom, noteBorderPaint)
            }
        }

        // 3. Draw Live Black MIDI Note Counter & Tool Mode HUD
        val formattedCount = NumberFormat.getIntegerInstance().format(notes.size)
        val hudLabel = "Notes: $formattedCount  |  Tool: ${currentTool.name}"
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
                if (currentTool == ToolMode.PENCIL) {
                    val note = MidiNote(pitch, snappedTick, snapTicks)
                    notes.add(note)
                    activeNote = note
                } else if (currentTool == ToolMode.RIBBON) {
                    addRibbonSegment(snappedTick, pitch, snappedTick, pitch)
                    lastTouchTick = snappedTick
                    lastTouchPitch = pitch
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (currentTool == ToolMode.PENCIL) {
                    activeNote?.let { note ->
                        val newEnd = max(note.startTick + snapTicks, ((tick / snapTicks) * snapTicks))
                        note.duration = newEnd - note.startTick
                    }
                } else if (currentTool == ToolMode.RIBBON && lastTouchTick >= 0) {
                    val currentTick = (tick / ribbonDensity) * ribbonDensity
                    addRibbonSegment(lastTouchTick, lastTouchPitch, currentTick, pitch)
                    lastTouchTick = currentTick
                    lastTouchPitch = pitch
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeNote = null
                lastTouchTick = -1L
                lastTouchPitch = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    // Interpolates smooth curves between finger points for Black MIDI ribbons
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
