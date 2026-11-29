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

    // MIDI Channel state (0-based: 0 = Ch 1, 9 = Ch 10 Percussion)
    var includeChannel10: Boolean = false
    var activeChannel: Int = 0

    fun createNewMidi(withChannel10: Boolean) {
        notes.clear()
        clipboard.clear()
        includeChannel10 = withChannel10
        if (!includeChannel10 && activeChannel == 9) {
            activeChannel = 0
        }
        scrollX = 0f
        invalidate()
    }

    fun getAvailableChannels(): List<Int> {
        return (1..16).filter { includeChannel10 || it != 10 }
    }

    // Left piano keyboard width & camera
    private val pianoKeyWidth = 110f
    var scrollX = 0f
    var scrollY = 1200f
    var pixelsPerTick = 0.25f
    var keyHeight = 26f

        // Real-time Oboe audio callbacks & playback cursor
    var onNoteOn: ((channel: Int, pitch: Int, velocity: Int) -> Unit)? = null
    var onNoteOff: ((channel: Int, pitch: Int) -> Unit)? = null
    var onAllNotesOff: (() -> Unit)? = null

    var isPlaying = false
    var playheadTick = 0L
    var bpm = 120f
    private var lastFrameNano = 0L
    private var lastSequencedTick = -1L

    private val playheadPaint = Paint().apply {
        color = Color.parseColor("#EF4444") // Red Domino playback cursor
        strokeWidth = 4f
    }

    // Active drawing state
    private var activeNote: MidiNote? = null
    private var lastTouchTick = -1L
    private var lastTouchPitch = -1

    // Left keyboard drag scrolling state
    private var isDraggingKeyboard = false
    private var lastKeyboardY = 0f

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
                val focusGridX = max(0f, detector.focusX - pianoKeyWidth)
                val tickAtFocus = (scrollX + focusGridX) / pixelsPerTick

                pixelsPerTick = (pixelsPerTick * detector.scaleFactor).coerceIn(0.02f, 4.0f)
                scrollX = max(0f, tickAtFocus * pixelsPerTick - focusGridX)
                invalidate()
                return true
            }
        }
    )

    // Grid & Note Paints
    private val bgPaint = Paint().apply { color = Color.parseColor("#1E1E24") }
    private val blackKeyRowPaint = Paint().apply { color = Color.parseColor("#16161B") }
    private val cRowHighlightPaint = Paint().apply { color = Color.parseColor("#252836") }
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

    // Left Piano Key Paints
    private val whiteKeyPaint = Paint().apply {
        color = Color.parseColor("#F1F5F9")
        style = Paint.Style.FILL
    }
    private val cKeyPaint = Paint().apply {
        color = Color.parseColor("#E0F2FE") // Subtle cyan tint on C keys like Domino
        style = Paint.Style.FILL
    }
    private val blackKeyPaint = Paint().apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL
    }
    private val keyBorderPaint = Paint().apply {
        color = Color.parseColor("#94A3B8")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val keyLabelPaint = Paint().apply {
        color = Color.parseColor("#1E293B")
        textSize = 20f
        isAntiAlias = true
        isFakeBoldText = true
    }
    private val keyDividerPaint = Paint().apply {
        color = Color.parseColor("#475569")
        strokeWidth = 3f
    }

    // HUD Paints
    private val hudBgPaint = Paint().apply {
        color = Color.argb(205, 15, 15, 20)
        style = Paint.Style.FILL
    }
    private val hudTextPaint = Paint().apply {
        color = Color.parseColor("#4ADE80")
        textSize = 36f
        isAntiAlias = true
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val firstPitch = max(0, 127 - ((scrollY + height) / keyHeight).toInt())
        val lastPitch = min(127, 127 - (scrollY / keyHeight).toInt())

        // 1. Draw horizontal grid rows to the right of the piano keys
        for (pitch in firstPitch..lastPitch) {
            val top = (127 - pitch) * keyHeight - scrollY
            if (isBlackKey(pitch)) {
                canvas.drawRect(pianoKeyWidth, top, width.toFloat(), top + keyHeight, blackKeyRowPaint)
            } else if (pitch % 12 == 0) {
                canvas.drawRect(pianoKeyWidth, top, width.toFloat(), top + keyHeight, cRowHighlightPaint)
            }
            canvas.drawLine(pianoKeyWidth, top + keyHeight, width.toFloat(), top + keyHeight, gridLinePaint)
        }

        // 2. Clip note rendering so notes never draw over the left piano keyboard
        canvas.save()
        canvas.clipRect(pianoKeyWidth, 0f, width.toFloat(), height.toFloat())

        val gridWidth = width.toFloat() - pianoKeyWidth
        val minVisibleTick = (scrollX / pixelsPerTick).toLong()
        val maxVisibleTick = ((scrollX + gridWidth) / pixelsPerTick).toLong()
        var selectedCount = 0

        for (i in 0 until notes.size) {
            val n = notes[i]
            if (n.isSelected) selectedCount++
            if (n.startTick + n.duration < minVisibleTick || n.startTick > maxVisibleTick) continue
            if (n.pitch < firstPitch || n.pitch > lastPitch) continue

            val left = pianoKeyWidth + (n.startTick * pixelsPerTick - scrollX)
            val right = max(left + 4f, pianoKeyWidth + ((n.startTick + n.duration) * pixelsPerTick - scrollX))
            val top = (127 - n.pitch) * keyHeight - scrollY + 1f
            val bottom = top + keyHeight - 2f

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
                // Advance playback cursor & trigger Oboe notes in real time
        if (isPlaying) {
            val now = System.nanoTime()
            if (lastFrameNano > 0L) {
                val deltaSec = (now - lastFrameNano) / 1_000_000_000.0
                val ticksPerSec = (bpm / 60.0) * 480.0
                val prevTick = playheadTick
                playheadTick += (deltaSec * ticksPerSec).toLong()

                // Auto-scroll camera if playhead moves off the right edge
                val playheadScreenX = pianoKeyWidth + (playheadTick * pixelsPerTick - scrollX)
                if (playheadScreenX > width - 120f) {
                    scrollX = max(0f, playheadTick * pixelsPerTick - (width * 0.25f))
                }

                // Trigger Note-Ons and Note-Offs crossed between prevTick and playheadTick
                var triggeredThisFrame = 0
                for (i in 0 until notes.size) {
                    val n = notes[i]
                    if (!includeChannel10 && n.channel == 9) continue
                    if (n.startTick in (prevTick + 1)..playheadTick) {
                        if (triggeredThisFrame < 64) {
                            onNoteOn?.invoke(n.channel, n.pitch, n.velocity)
                            triggeredThisFrame++
                        }
                    }
                    val endTick = n.startTick + n.duration
                    if (endTick in (prevTick + 1)..playheadTick) {
                        onNoteOff?.invoke(n.channel, n.pitch)
                    }
                }
            }
            lastFrameNano = now
            postInvalidateOnAnimation()
        } else {
            lastFrameNano = 0L
        }

        // Draw red playhead cursor line
        val cursorX = pianoKeyWidth + (playheadTick * pixelsPerTick - scrollX)
        if (cursorX >= pianoKeyWidth && cursorX <= width.toFloat()) {
            canvas.drawLine(cursorX, 0f, cursorX, height.toFloat(), playheadPaint)
        }

        canvas.restore()

        // 3. Draw Left-Edge Domino Piano Keyboard (pinned on left)
        for (pitch in firstPitch..lastPitch) {
            val top = (127 - pitch) * keyHeight - scrollY
            val bottom = top + keyHeight
            val black = isBlackKey(pitch)

            val keyPaint = when {
                black -> blackKeyPaint
                pitch % 12 == 0 -> cKeyPaint
                else -> whiteKeyPaint
            }

            canvas.drawRect(0f, top, pianoKeyWidth, bottom, keyPaint)
            canvas.drawRect(0f, top, pianoKeyWidth, bottom, keyBorderPaint)

            // Draw note labels on every C note (e.g., C3, C4, C5)
            if (pitch % 12 == 0) {
                val octave = (pitch / 12) - 1
                canvas.drawText("C$octave", 12f, bottom - (keyHeight * 0.25f), keyLabelPaint)
            }
        }
        // Vertical separator line between piano keys and grid
        canvas.drawLine(pianoKeyWidth, 0f, pianoKeyWidth, height.toFloat(), keyDividerPaint)

        // 4. Draw Live HUD Counter (positioned right of piano keys & below scrollable toolbar)
        val fmt = NumberFormat.getIntegerInstance()
        val selText = if (selectedCount > 0) " (${fmt.format(selectedCount)} sel)" else ""
        val ch10Status = if (includeChannel10) "Ch10: ON" else "Ch10: OFF"
        val hudLabel = "Notes: ${fmt.format(notes.size)}$selText | Ch ${activeChannel + 1} ($ch10Status) | Vel: $currentVelocity"
        val hudLeft = pianoKeyWidth + 20f
        val textWidth = hudTextPaint.measureText(hudLabel)
        canvas.drawRoundRect(hudLeft, 130f, hudLeft + textWidth + 44f, 202f, 16f, 16f, hudBgPaint)
        canvas.drawText(hudLabel, hudLeft + 22f, 177f, hudTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)

        if (event.pointerCount >= 2) {
activeNote = null
isSelecting = false
isMovingSelection = false
isDraggingKeyboard = false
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
if (isDraggingKeyboard) {
isDraggingKeyboard = false
return true
}
}
if (isTwoFingerGesture) return true
// Handle vertical pitch scrolling when touching the left piano keys
if (event.actionMasked == MotionEvent.ACTION_DOWN && event.x <= pianoKeyWidth) {
isDraggingKeyboard = true
lastKeyboardY = event.y
return true
}
if (isDraggingKeyboard) {
if (event.actionMasked == MotionEvent.ACTION_MOVE) {
val dy = event.y - lastKeyboardY
val maxScrollY = max(0f, 128 * keyHeight - height)
scrollY = (scrollY - dy).coerceIn(0f, maxScrollY)
lastKeyboardY = event.y
invalidate()
}
return true
}
val gridX = max(0f, event.x - pianoKeyWidth)
val tick = max(0L, ((gridX + scrollX) / pixelsPerTick).toLong())
val pitch = (127 - ((event.y + scrollY) / keyHeight).toInt()).coerceIn(0, 127)
when (event.actionMasked) {
MotionEvent.ACTION_DOWN -> {
val snappedTick = (tick / snapTicks) * snapTicks
when (currentTool) {
ToolMode.PENCIL -> {
clearSelection()
val note = MidiNote(pitch, snappedTick, snapTicks, currentVelocity, channel = activeChannel)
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
isMovingSelection = true
dragLastTick = snappedTick
dragLastPitch = pitch
} else {
clearSelection()
isSelecting = true
selectStartX = max(pianoKeyWidth, event.x)
selectStartY = event.y
selectCurrentX = selectStartX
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
if (isMovingSelection) {
val snappedTick = (tick / snapTicks) * snapTicks
val deltaTick = snappedTick - dragLastTick
val deltaPitch = pitch - dragLastPitch
if (deltaTick != 0L || deltaPitch != 0) {
moveSelectedNotes(deltaTick, deltaPitch)
dragLastTick = snappedTick
dragLastPitch = pitch
}
} else if (isSelecting) {
selectCurrentX = max(pianoKeyWidth, event.x)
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
isMovingSelection = false
invalidate()
return true
}
}
return super.onTouchEvent(event)
}
private fun moveSelectedNotes(deltaTick: Long, deltaPitch: Int) {
var safeDeltaTick = deltaTick
var safeDeltaPitch = deltaPitch
for (i in 0 until notes.size) {
val n = notes[i]
if (!n.isSelected) continue
if (n.startTick + safeDeltaTick < 0L) safeDeltaTick = -n.startTick
if (n.pitch + safeDeltaPitch > 127) safeDeltaPitch = 127 - n.pitch
if (n.pitch + safeDeltaPitch < 0) safeDeltaPitch = -n.pitch
}
for (i in 0 until notes.size) {
val n = notes[i]
if (!n.isSelected) continue
n.startTick += safeDeltaTick
n.pitch += safeDeltaPitch
}
}
fun copySelected(): Int {
clipboard.clear()
var minStart = Long.MAX_VALUE
for (i in 0 until notes.size) {
val n = notes[i]
if (n.isSelected && n.startTick < minStart) minStart = n.startTick
}
if (minStart == Long.MAX_VALUE) return 0
for (i in 0 until notes.size) {
val n = notes[i]
if (n.isSelected) {
clipboard.add(
n.copy(startTick = n.startTick - minStart, isSelected = true)
)
}
}
return clipboard.size
}
fun pasteClipboard() {
if (clipboard.isEmpty()) return
clearSelection()
val pasteBaseTick = (((scrollX + 80f) / pixelsPerTick).toLong() / snapTicks) * snapTicks
for (i in 0 until clipboard.size) {
val c = clipboard[i]
notes.add(
c.copy(startTick = pasteBaseTick + c.startTick, isSelected = true)
)
}
currentTool = ToolMode.SELECT
invalidate()
}
fun applyVelocityToSelected(newVelocity: Int) {
val clamped = newVelocity.coerceIn(1, 127)
for (i in 0 until notes.size) {
if (notes[i].isSelected) notes[i].velocity = clamped
}
invalidate()
}
fun applyVelocityToEntireTrack(newVelocity: Int) {
val clamped = newVelocity.coerceIn(1, 127)
for (i in 0 until notes.size) {
notes[i].velocity = clamped
}
invalidate()
}
private fun updateMarqueeSelection() {
val leftX = max(0f, min(selectStartX, selectCurrentX) - pianoKeyWidth)
val rightX = max(0f, max(selectStartX, selectCurrentX) - pianoKeyWidth)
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
fun togglePlayback() {
        isPlaying = !isPlaying
        if (isPlaying) {
            lastFrameNano = System.nanoTime()
            invalidate()
        } else {
            onAllNotesOff?.invoke()
            invalidate()
        }
    }

    fun stopAndRewind() {
        isPlaying = false
        playheadTick = 0L
        scrollX = 0f
        onAllNotesOff?.invoke()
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
notes.add(MidiNote(interpPitch, interpTick, ribbonDensity, currentVelocity, channel = activeChannel))
}
}
private fun isBlackKey(pitch: Int): Boolean {
return when (pitch % 12) {
1, 3, 6, 8, 10 -> true
else -> false
}
}
}
