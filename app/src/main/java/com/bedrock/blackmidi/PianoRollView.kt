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
    val tempoEvents = ArrayList<TempoEvent>().apply { add(TempoEvent(0L, 120f)) }
    val sustainEvents = ArrayList<SustainEvent>()
    private val clipboard = ArrayList<MidiNote>()

    var currentTool = ToolMode.RIBBON
    var currentVelocity = 100
    var snapTicks = 30L
    var ribbonDensity = 15L

    // MIDI Channel state (0-based: 0 = Ch 1, 9 = Ch 10 Percussion)
    var includeChannel10: Boolean = false
    var activeChannel: Int = 0

    // Layout dimensions: Left keyboard + Top Measure Ruler + Tempo/Sustain Track
    private val pianoKeyWidth = 110f
    private val rulerTop = 100f
    private val rulerBottom = 142f
    private val laneBottom = 180f // 142..180 = Tempo & Sustain track

    var scrollX = 0f
    var scrollY = 1200f
    var pixelsPerTick = 0.25f
    var keyHeight = 26f

    // Active drawing & scrubbing state
    private var activeNote: MidiNote? = null
    private var lastTouchTick = -1L
    private var lastTouchPitch = -1
    private var isDraggingKeyboard = false
    private var lastKeyboardY = 0f
    private var isScrubbingRuler = false

    // Selection & drag-to-move state
    private var isSelecting = false
    private var isMovingSelection = false
    private var selectStartX = 0f
    private var selectStartY = 0f
    private var selectCurrentX = 0f
    private var selectCurrentY = 0f
    private var dragLastTick = 0L
    private var dragLastPitch = 0

    // Two-finger pan & pinch zoom
    private var isTwoFingerGesture = false
    private var lastPanFocusX = 0f
    private var lastPanFocusY = 0f

    // Real-time Oboe audio callbacks & playback state
    var onNoteOn: ((channel: Int, pitch: Int, velocity: Int) -> Unit)? = null
    var onNoteOff: ((channel: Int, pitch: Int) -> Unit)? = null
    var onAllNotesOff: (() -> Unit)? = null

    var isPlaying = false
    var playheadTick = 0L
    private var lastFrameNano = 0L
    private var sustainPedalDown = false
    private val sustainedNotes = HashSet<Int>() // (channel shl 8) or pitch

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

    // Paints
    private val bgPaint = Paint().apply { color = Color.parseColor("#1E1E24") }
    private val blackKeyRowPaint = Paint().apply { color = Color.parseColor("#16161B") }
    private val cRowHighlightPaint = Paint().apply { color = Color.parseColor("#252836") }
    private val gridLinePaint = Paint().apply {
        color = Color.parseColor("#2E2E38")
        strokeWidth = 2f
    }
    private val beatLinePaint = Paint().apply {
        color = Color.parseColor("#334155")
        strokeWidth = 2f
    }
    private val measureLinePaint = Paint().apply {
        color = Color.parseColor("#64748B")
        strokeWidth = 3.5f
    }
    private val rulerBgPaint = Paint().apply { color = Color.parseColor("#0F172A") }
    private val laneBgPaint = Paint().apply { color = Color.parseColor("#1E293B") }
    private val sustainFillPaint = Paint().apply { color = Color.argb(110, 16, 185, 129) }
    private val tempoTagPaint = Paint().apply { color = Color.parseColor("#9333EA") }
    private val rulerTextPaint = Paint().apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 24f
        isAntiAlias = true
        isFakeBoldText = true
    }
    private val tagTextPaint = Paint().apply {
        color = Color.WHITE
        textSize = 21f
        isAntiAlias = true
        isFakeBoldText = true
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
    private val whiteKeyPaint = Paint().apply { color = Color.parseColor("#F1F5F9") }
    private val cKeyPaint = Paint().apply { color = Color.parseColor("#E0F2FE") }
    private val blackKeyPaint = Paint().apply { color = Color.parseColor("#0F172A") }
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
    private val playheadPaint = Paint().apply {
        color = Color.parseColor("#EF4444")
        strokeWidth = 4f
    }
    private val hudBgPaint = Paint().apply { color = Color.argb(205, 15, 15, 20) }
    private val hudTextPaint = Paint().apply {
        color = Color.parseColor("#4ADE80")
        textSize = 32f
        isAntiAlias = true
        isFakeBoldText = true
    }

    fun createNewMidi(withChannel10: Boolean) {
        notes.clear()
        clipboard.clear()
        tempoEvents.clear()
        tempoEvents.add(TempoEvent(0L, 120f))
        sustainEvents.clear()
        includeChannel10 = withChannel10
        if (!includeChannel10 && activeChannel == 9) activeChannel = 0
        playheadTick = 0L
        scrollX = 0f
        invalidate()
    }

    fun getAvailableChannels(): List<Int> {
        return (1..16).filter { includeChannel10 || it != 10 }
    }

    fun getCurrentBpmAtTick(tick: Long): Float {
        var activeBpm = 120f
        for (i in 0 until tempoEvents.size) {
            if (tempoEvents[i].tick <= tick) {
                activeBpm = tempoEvents[i].bpm
            } else {
                break
            }
        }
        return activeBpm
    }

    fun setTempoAtCurrentPlayhead(newBpm: Float, midSongAtPlayhead: Boolean) {
        val clamped = newBpm.coerceIn(20f, 999f)
        val targetTick = if (midSongAtPlayhead) (playheadTick / snapTicks) * snapTicks else 0L
        tempoEvents.removeAll { it.tick == targetTick }
        tempoEvents.add(TempoEvent(targetTick, clamped))
        tempoEvents.sortBy { it.tick }
        invalidate()
    }

    fun addSustainEventAtPlayhead(isDown: Boolean) {
        val targetTick = (playheadTick / snapTicks) * snapTicks
        sustainEvents.removeAll { it.tick == targetTick && it.channel == activeChannel }
        sustainEvents.add(SustainEvent(targetTick, isDown, activeChannel))
        sustainEvents.sortBy { it.tick }
        invalidate()
    }

    fun clearAutomationTracks() {
        tempoEvents.clear()
        tempoEvents.add(TempoEvent(0L, 120f))
        sustainEvents.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val gridTop = laneBottom
        val gridWidth = width.toFloat() - pianoKeyWidth
        val minVisibleTick = (scrollX / pixelsPerTick).toLong()
        val maxVisibleTick = ((scrollX + gridWidth) / pixelsPerTick).toLong()

        // 1. Draw Piano Roll Pitch Rows (clipped below top measure/automation bar)
        canvas.save()
        canvas.clipRect(pianoKeyWidth, gridTop, width.toFloat(), height.toFloat())

        val firstPitch = max(0, 127 - ((scrollY + (height - gridTop)) / keyHeight).toInt())
        val lastPitch = min(127, 127 - (scrollY / keyHeight).toInt())

        for (pitch in firstPitch..lastPitch) {
            val top = gridTop + (127 - pitch) * keyHeight - scrollY
            if (isBlackKey(pitch)) {
canvas.drawRect(pianoKeyWidth, top, width.toFloat(), top + keyHeight, blackKeyRowPaint)
} else if (pitch % 12 == 0) {
canvas.drawRect(pianoKeyWidth, top, width.toFloat(), top + keyHeight, cRowHighlightPaint)
}
canvas.drawLine(pianoKeyWidth, top + keyHeight, width.toFloat(), top + keyHeight, gridLinePaint)
}
// 2. Draw Vertical Beat (480 ticks) & Measure (1920 ticks) Lines on Piano Roll
val beatTicks = 480L
val measureTicks = 1920L
val firstBeatTick = (minVisibleTick / beatTicks) * beatTicks
var tickLine = firstBeatTick
while (tickLine <= maxVisibleTick + beatTicks) {
val x = pianoKeyWidth + (tickLine * pixelsPerTick - scrollX)
if (x >= pianoKeyWidth && x <= width.toFloat()) {
val isMeasure = (tickLine % measureTicks == 0L)
canvas.drawLine(x, gridTop, x, height.toFloat(), if (isMeasure) measureLinePaint else beatLinePaint)
}
tickLine += beatTicks
}
// 3. Draw Notes
var selectedCount = 0
for (i in 0 until notes.size) {
val n = notes[i]
if (n.isSelected) selectedCount++
if (n.startTick + n.duration < minVisibleTick || n.startTick > maxVisibleTick) continue
if (n.pitch < firstPitch || n.pitch > lastPitch) continue
val left = pianoKeyWidth + (n.startTick * pixelsPerTick - scrollX)
val right = max(left + 4f, pianoKeyWidth + ((n.startTick + n.duration) * pixelsPerTick - scrollX))
val top = gridTop + (127 - n.pitch) * keyHeight - scrollY + 1f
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
canvas.restore()
// 4. Draw Top Measure Bar (100..142) & Tempo/Sustain Track (142..180)
canvas.drawRect(0f, rulerTop, width.toFloat(), rulerBottom, rulerBgPaint)
canvas.drawRect(0f, rulerBottom, width.toFloat(), laneBottom, laneBgPaint)
canvas.drawText("M / BPM", 10f, 130f, rulerTextPaint)
canvas.drawText("SUS", 10f, 169f, rulerTextPaint)
canvas.save()
canvas.clipRect(pianoKeyWidth, rulerTop, width.toFloat(), laneBottom)
// Draw Sustain Pedal held regions on the Sustain Track
var susHeld = false
var susStartTick = 0L
for (i in 0 until sustainEvents.size) {
val se = sustainEvents[i]
if (se.isDown && !susHeld) {
susHeld = true
susStartTick = se.tick
} else if (!se.isDown && susHeld) {
val left = pianoKeyWidth + (susStartTick * pixelsPerTick - scrollX)
val right = pianoKeyWidth + (se.tick * pixelsPerTick - scrollX)
canvas.drawRect(left, rulerBottom, right, laneBottom, sustainFillPaint)
canvas.drawText("SUS", max(pianoKeyWidth + 4f, left + 6f), laneBottom - 10f, tagTextPaint)
susHeld = false
}
}
if (susHeld) {
val left = pianoKeyWidth + (susStartTick * pixelsPerTick - scrollX)
canvas.drawRect(left, rulerBottom, width.toFloat(), laneBottom, sustainFillPaint)
canvas.drawText("SUS ON", max(pianoKeyWidth + 4f, left + 6f), laneBottom - 10f, tagTextPaint)
}
// Draw Measure Numbers along the Top Measure Ruler
var mTick = (minVisibleTick / measureTicks) * measureTicks
while (mTick <= maxVisibleTick + measureTicks) {
val x = pianoKeyWidth + (mTick * pixelsPerTick - scrollX)
val measureNum = (mTick / measureTicks) + 1
canvas.drawLine(x, rulerTop, x, laneBottom, measureLinePaint)
canvas.drawText("$measureNum", x + 8f, rulerBottom - 12f, rulerTextPaint)
mTick += measureTicks
}
// Draw Mid-Song BPM Automation Flags
for (i in 0 until tempoEvents.size) {
val te = tempoEvents[i]
val x = pianoKeyWidth + (te.tick * pixelsPerTick - scrollX)
if (x < pianoKeyWidth - 120f || x > width.toFloat()) continue
val label = "BPM ${te.bpm.roundToInt()}"
val w = tagTextPaint.measureText(label) + 16f
canvas.drawRoundRect(x, rulerBottom + 3f, x + w, laneBottom - 3f, 8f, 8f, tempoTagPaint)
canvas.drawText(label, x + 8f, laneBottom - 11f, tagTextPaint)
}
canvas.restore()
// 5. Draw Left-Edge Piano Keys (below top measure bar)
canvas.save()
canvas.clipRect(0f, gridTop, pianoKeyWidth, height.toFloat())
for (pitch in firstPitch..lastPitch) {
val top = gridTop + (127 - pitch) * keyHeight - scrollY
val bottom = top + keyHeight
val keyPaint = when {
isBlackKey(pitch) -> blackKeyPaint
pitch % 12 == 0 -> cKeyPaint
else -> whiteKeyPaint
}
canvas.drawRect(0f, top, pianoKeyWidth, bottom, keyPaint)
canvas.drawRect(0f, top, pianoKeyWidth, bottom, keyBorderPaint)
if (pitch % 12 == 0) {
val octave = (pitch / 12) - 1
canvas.drawText("C$octave", 12f, bottom - (keyHeight * 0.25f), keyLabelPaint)
}
}
canvas.restore()
canvas.drawLine(pianoKeyWidth, rulerTop, pianoKeyWidth, height.toFloat(), keyDividerPaint)
canvas.drawLine(0f, laneBottom, width.toFloat(), laneBottom, keyDividerPaint)
// 6. Real-Time Playback Engine (follows Mid-Song BPM changes & CC64 Sustain)
val activeBpm = getCurrentBpmAtTick(playheadTick)
if (isPlaying) {
val now = System.nanoTime()
if (lastFrameNano > 0L) {
val deltaSec = (now - lastFrameNano) / 1_000_000_000.0
val ticksPerSec = (activeBpm / 60.0) * 480.0
val prevTick = playheadTick
playheadTick += (deltaSec * ticksPerSec).toLong()
val playheadScreenX = pianoKeyWidth + (playheadTick * pixelsPerTick - scrollX)
if (playheadScreenX > width - 120f) {
scrollX = max(0f, playheadTick * pixelsPerTick - (width * 0.25f))
}
// Process Sustain Pedal events crossed in this frame
for (i in 0 until sustainEvents.size) {
val se = sustainEvents[i]
if (se.tick in (prevTick + 1)..playheadTick) {
sustainPedalDown = se.isDown
if (!sustainPedalDown) {
for (key in sustainedNotes) {
onNoteOff?.invoke(key shr 8, key and 0x7F)
}
sustainedNotes.clear()
}
}
}
// Trigger Notes
var triggeredThisFrame = 0
for (i in 0 until notes.size) {
val n = notes[i]
if (!includeChannel10 && n.channel == 9) continue
val key = (n.channel shl 8) or n.pitch
if (n.startTick in (prevTick + 1)..playheadTick) {
if (triggeredThisFrame < 64) {
sustainedNotes.remove(key)
onNoteOn?.invoke(n.channel, n.pitch, n.velocity)
triggeredThisFrame++
}
}
val endTick = n.startTick + n.duration
if (endTick in (prevTick + 1)..playheadTick) {
if (sustainPedalDown) {
sustainedNotes.add(key)
} else {
onNoteOff?.invoke(n.channel, n.pitch)
}
}
}
}
lastFrameNano = now
postInvalidateOnAnimation()
} else {
lastFrameNano = 0L
}
// Draw Red Playhead Line across Ruler + Piano Roll
val cursorX = pianoKeyWidth + (playheadTick * pixelsPerTick - scrollX)
if (cursorX >= pianoKeyWidth && cursorX <= width.toFloat()) {
canvas.drawLine(cursorX, rulerTop, cursorX, height.toFloat(), playheadPaint)
}
// 7. HUD Counter (below the top Measure/Sustain bar)
val fmt = NumberFormat.getIntegerInstance()
val currentMeasure = (playheadTick / measureTicks) + 1
val selText = if (selectedCount > 0) " (${fmt.format(selectedCount)} sel)" else ""
val hudLabel = "Notes: ${fmt.format(notes.size)}$selText | M$currentMeasure | ${activeBpm.roundToInt()} BPM | Ch ${activeChannel + 1}"
val hudLeft = pianoKeyWidth + 16f
val textWidth = hudTextPaint.measureText(hudLabel)
canvas.drawRoundRect(hudLeft, laneBottom + 14f, hudLeft + textWidth + 36f, laneBottom + 72f, 14f, 14f, hudBgPaint)
canvas.drawText(hudLabel, hudLeft + 18f, laneBottom + 54f, hudTextPaint)
}
override fun onTouchEvent(event: MotionEvent): Boolean {
scaleDetector.onTouchEvent(event)
if (event.pointerCount >= 2) {
activeNote = null
isSelecting = false
isMovingSelection = false
isDraggingKeyboard = false
isScrubbingRuler = false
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
val maxScrollY = max(0f, 128 * keyHeight - (height - laneBottom))
scrollY = (scrollY - dy).coerceIn(0f, maxScrollY)
lastPanFocusX = focusX
lastPanFocusY = focusY
invalidate()
}
return true
}
if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
isTwoFingerGesture = false
if (isDraggingKeyboard || isScrubbingRuler) {
isDraggingKeyboard = false
isScrubbingRuler = false
return true
}
}
if (isTwoFingerGesture) return true
val gridX = max(0f, event.x - pianoKeyWidth)
val tick = max(0L, ((gridX + scrollX) / pixelsPerTick).toLong())
// Tapping/dragging along the Top Measure Ruler scrubs the playhead position
if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y in rulerTop..laneBottom && event.x > pianoKeyWidth) {
isScrubbingRuler = true
playheadTick = (tick / snapTicks) * snapTicks
invalidate()
return true
}
if (isScrubbingRuler) {
if (event.actionMasked == MotionEvent.ACTION_MOVE) {
playheadTick = (tick / snapTicks) * snapTicks
invalidate()
}
return true
}
val pitch = (127 - ((event.y - laneBottom + scrollY) / keyHeight).toInt()).coerceIn(0, 127)
// Left Piano Keyboard vertical scrolling + note preview
if (event.actionMasked == MotionEvent.ACTION_DOWN && event.x <= pianoKeyWidth && event.y > laneBottom) {
isDraggingKeyboard = true
lastKeyboardY = event.y
onNoteOn?.invoke(activeChannel, pitch, currentVelocity)
return true
}
if (isDraggingKeyboard) {
if (event.actionMasked == MotionEvent.ACTION_MOVE) {
val dy = event.y - lastKeyboardY
val maxScrollY = max(0f, 128 * keyHeight - (height - laneBottom))
scrollY = (scrollY - dy).coerceIn(0f, maxScrollY)
lastKeyboardY = event.y
invalidate()
}
return true
}
when (event.actionMasked) {
MotionEvent.ACTION_DOWN -> {
val snappedTick = (tick / snapTicks) * snapTicks
when (currentTool) {
ToolMode.PENCIL -> {
clearSelection()
val note = MidiNote(pitch, snappedTick, snapTicks, currentVelocity, channel = activeChannel)
notes.add(note)
activeNote = note
onNoteOn?.invoke(activeChannel, pitch, currentVelocity)
}
ToolMode.RIBBON -> {
clearSelection()
addRibbonSegment(snappedTick, pitch, snappedTick, pitch)
lastTouchTick = snappedTick
lastTouchPitch = pitch
onNoteOn?.invoke(activeChannel, pitch, currentVelocity)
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
selectStartY = max(laneBottom, event.y)
selectCurrentX = selectStartX
selectCurrentY = selectStartY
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
selectCurrentY = max(laneBottom, event.y)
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
clipboard.add(n.copy(startTick = n.startTick - minStart, isSelected = true))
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
notes.add(c.copy(startTick = pasteBaseTick + c.startTick, isSelected = true))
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
val topY = max(0f, min(selectStartY, selectCurrentY) - laneBottom)
val bottomY = max(0f, max(selectStartY, selectCurrentY) - laneBottom)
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
sustainedNotes.clear()
sustainPedalDown = false
onAllNotesOff?.invoke()
invalidate()
}
}
fun stopAndRewind() {
isPlaying = false
playheadTick = 0L
scrollX = 0f
sustainedNotes.clear()
sustainPedalDown = false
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

               }
            } catch (e: Exception) {
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (nativeLoaded) {
            try {
                initAudioEngine()
            } catch (e: Throwable) {
            }
        }

        val root = FrameLayout(this)
        pianoRoll = PianoRollView(this)
        pianoRoll.onNoteOn = { ch, pitch, vel ->
            if (nativeLoaded) nativeNoteOn(ch, pitch, vel)
        }
        pianoRoll.onNoteOff = { ch, pitch ->
            if (nativeLoaded) nativeNoteOff(ch, pitch)
        }
        pianoRoll.onAllNotesOff = {
            if (nativeLoaded) nativeAllNotesOff()
        }
        root.addView(pianoRoll)

        val topToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12, 16, 20, 8)
        }

        fun makeBtn(label: String, hexColor: String, action: () -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 12f
                setBackgroundColor(Color.parseColor(hexColor))
                setTextColor(Color.WHITE)
                setOnClickListener { action() }
            }
        }

        topToolbar.addView(makeBtn("New MIDI", "#2563EB") {
            val options = arrayOf(
                "With Channel/Track 10 (All 16 Channels)",
                "Without Channel/Track 10 (No Percussion)"
            )
            AlertDialog.Builder(this)
                .setTitle("Create New MIDI")
                .setItems(options) { _, which ->
                    val withCh10 = (which == 0)
                    pianoRoll.createNewMidi(withCh10)
                    val modeText = if (withCh10) "With Ch 10" else "Without Ch 10"
                    Toast.makeText(this, "New MIDI created ($modeText)", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        })

        topToolbar.addView(makeBtn("Play / Pause", "#15803D") {
            pianoRoll.togglePlayback()
        })

        topToolbar.addView(makeBtn("Stop", "#B45309") {
            pianoRoll.stopAndRewind()
        })

        topToolbar.addView(makeBtn("BPM", "#9333EA") {
            showBpmDialog()
        })

        topToolbar.addView(makeBtn("Sustain", "#0D9488") {
            val options = arrayOf(
                "Sustain Pedal DOWN (Hold Notes at Playhead)",
                "Sustain Pedal UP (Release Notes at Playhead)",
                "Clear All BPM & Sustain Events"
            )
            AlertDialog.Builder(this)
                .setTitle("Sustain & Automation Track")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> pianoRoll.addSustainEventAtPlayhead(true)
                        1 -> pianoRoll.addSustainEventAtPlayhead(false)
                        2 -> pianoRoll.clearAutomationTracks()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        })

        topToolbar.addView(makeBtn("Import", "#0891B2") {
            importMidiLauncher.launch(arrayOf("audio/midi", "audio/x-midi", "*/*"))
        })

        topToolbar.addView(makeBtn("Export", "#16A34A") {
            exportMidiLauncher.launch("BlackMIDIMobile_Export.mid")
        })

        topToolbar.addView(makeBtn("Channel", "#7C3AED") {
            val channels = pianoRoll.getAvailableChannels()
            val labels = channels.map { ch ->
                if (ch == 10) "Channel 10 (Percussion)" else "Channel $ch"
            }.toTypedArray()

            AlertDialog.Builder(this)
                .setTitle("Select Active Track / Channel")
                .setItems(labels) { _, which ->
                    pianoRoll.activeChannel = channels[which] - 1
                    pianoRoll.invalidate()
                }
                .show()
        })

        topToolbar.addView(makeBtn("Pencil", "#334155") {
            pianoRoll.currentTool = ToolMode.PENCIL
            pianoRoll.invalidate()
        })

        topToolbar.addView(makeBtn("Ribbon", "#0284C7") {
            pianoRoll.currentTool = ToolMode.RIBBON
            pianoRoll.invalidate()
        })

        topToolbar.addView(makeBtn("Select", "#D97706") {
            pianoRoll.currentTool = ToolMode.SELECT
            pianoRoll.invalidate()
        })

        topToolbar.addView(makeBtn("Copy", "#0F766E") {
            val count = pianoRoll.copySelected()
            Toast.makeText(this, "Copied $count notes", Toast.LENGTH_SHORT).show()
        })

        topToolbar.addView(makeBtn("Paste", "#059669") {
            pianoRoll.pasteClipboard()
        })

        topToolbar.addView(makeBtn("Del Sel", "#B91C1C") {
            pianoRoll.deleteSelected()
        })

        topToolbar.addView(makeBtn("Clear", "#7F1D1D") {
            pianoRoll.notes.clear()
            pianoRoll.invalidate()
        })

        val toolbarScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(topToolbar)
        }

        val topParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        )
        root.addView(toolbarScroll, topParams)

        val velocityBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(220, 15, 23, 42))
            setPadding(24, 12, 24, 12)
        }

        val velLabel = TextView(this).apply {
            text = "Vel: 100"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 0, 16, 0)
        }

        val velSeekBar = SeekBar(this).apply {
            max = 126
            progress = 99
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {val vel = progress + 1
pianoRoll.currentVelocity = vel
velLabel.text = "Vel: $vel"
pianoRoll.applyVelocityToSelected(vel)
}
override fun onStartTrackingTouch(seekBar: SeekBar?) {}
override fun onStopTrackingTouch(seekBar: SeekBar?) {}
})
}
val applyTrackVelBtn = makeBtn("Set Track Vel", "#4F46E5") {
pianoRoll.applyVelocityToEntireTrack(pianoRoll.currentVelocity)
Toast.makeText(
this,
"All track notes set to velocity ${pianoRoll.currentVelocity}",
Toast.LENGTH_SHORT
).show()
}
velocityBar.addView(velLabel)
velocityBar.addView(velSeekBar)
velocityBar.addView(applyTrackVelBtn)
val bottomParams = FrameLayout.LayoutParams(
FrameLayout.LayoutParams.MATCH_PARENT,
FrameLayout.LayoutParams.WRAP_CONTENT,
Gravity.BOTTOM
)
root.addView(velocityBar, bottomParams)
setContentView(root)
}
private fun showBpmDialog() {
val options = arrayOf(
"Insert Mid-Song BPM Change at Playhead (Measure ${(pianoRoll.playheadTick / 1920L) + 1})",
"Set Starting Song BPM (Measure 1)"
)
AlertDialog.Builder(this)
.setTitle("Tempo / BPM Track")
.setItems(options) { _, which ->
val midSong = (which == 0)
val input = EditText(this).apply {
inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
hint = "e.g., 120, 240, 480"
setText("${pianoRoll.getCurrentBpmAtTick(pianoRoll.playheadTick).toInt()}")
}
AlertDialog.Builder(this)
.setTitle(if (midSong) "Mid-Song BPM at Playhead" else "Starting BPM")
.setView(input)
.setPositiveButton("Apply") { _, _ ->
val bpmVal = input.text.toString().toFloatOrNull()
if (bpmVal != null && bpmVal in 20f..999f) {
pianoRoll.setTempoAtCurrentPlayhead(bpmVal, midSong)
Toast.makeText(this, "BPM set to $bpmVal", Toast.LENGTH_SHORT).show()
} else {
Toast.makeText(this, "Enter a BPM between 20 and 999", Toast.LENGTH_SHORT).show()
}
}
.setNegativeButton("Cancel", null)
.show()
}
.setNegativeButton("Cancel", null)
.show()
}
}            
