package com.bedrock.blackmidi

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.text.NumberFormat

class MainActivity : AppCompatActivity() {

    companion object {
        var nativeLoaded = false
        init {
            try {
                System.loadLibrary("blackmidi")
                nativeLoaded = true
            } catch (e: UnsatisfiedLinkError) {
                nativeLoaded = false
            }
        }
    }

    external fun initAudioEngine(): Boolean
    external fun nativeNoteOn(channel: Int, pitch: Int, velocity: Int)
    external fun nativeNoteOff(channel: Int, pitch: Int)
    external fun nativeAllNotesOff()
    private lateinit var pianoRoll: PianoRollView

    // File Picker: Import .mid
        private val importMidiLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val imported = MidiFileIO.importMidi(stream)
                    pianoRoll.notes.clear()
                    pianoRoll.notes.addAll(imported.notes)
                    pianoRoll.tempoEvents.clear()
                    pianoRoll.tempoEvents.addAll(imported.tempoEvents)
                    pianoRoll.sustainEvents.clear()
                    pianoRoll.sustainEvents.addAll(imported.sustainEvents)
                    pianoRoll.includeChannel10 = imported.hasChannel10
                    pianoRoll.playheadTick = 0L
                    pianoRoll.scrollX = 0f
                    pianoRoll.invalidate()

                    val countText = NumberFormat.getIntegerInstance().format(imported.notes.size)
                    Toast.makeText(this, "Imported $countText notes", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val exportMidiLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("audio/midi")
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { stream ->
                    MidiFileIO.exportMidi(
                        outputStream = stream,
                        notes = pianoRoll.notes,
                        tempoEvents = pianoRoll.tempoEvents,
                        sustainEvents = pianoRoll.sustainEvents,
                        includeChannel10 = pianoRoll.includeChannel10
                    )
                    val countText = NumberFormat.getIntegerInstance().format(pianoRoll.notes.size)
                    Toast.makeText(this, "Exported $countText notes to MIDI!", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    

    // File Picker: Export .mid
    private val exportMidiLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("audio/midi")
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { stream ->
                    MidiFileIO.exportMidi(
                        outputStream = stream,
                        notes = pianoRoll.notes,
                        includeChannel10 = pianoRoll.includeChannel10
                    )
                    val countText = NumberFormat.getIntegerInstance().format(pianoRoll.notes.size)
                    Toast.makeText(this, "Exported $countText notes to MIDI!", Toast.LENGTH_LONG).show()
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
            setPadding(12, 20, 20, 12)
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

        topToolbar.addView(makeBtn("Import", "#0891B2") {
            importMidiLauncher.launch(arrayOf("audio/midi", "audio/x-midi", "*/*"))
        })

        topToolbar.addView(makeBtn("Export", "#16A34A") {
            exportMidiLauncher.launch("BlackMIDIMobile_Export.mid")
        })
                topToolbar.addView(makeBtn("Play / Pause", "#15803D") {
            pianoRoll.togglePlayback()
        })

        topToolbar.addView(makeBtn("Stop", "#B45309") {
            pianoRoll.stopAndRewind()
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

        topToolbar.addView(makeBtn("Copy", "#0D9488") {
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
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val vel = progress + 1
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
}
