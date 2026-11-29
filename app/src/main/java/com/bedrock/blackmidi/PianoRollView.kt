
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
