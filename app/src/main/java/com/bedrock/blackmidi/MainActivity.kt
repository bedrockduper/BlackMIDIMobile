package com.bedrock.blackmidi

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (nativeLoaded) {
            try {
                initAudioEngine()
            } catch (e: Throwable) {
                // Prevent startup crash if JNI signature mismatches
            }
        }

        val root = FrameLayout(this)
        val pianoRoll = PianoRollView(this)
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

        val topParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        )
        root.addView(topToolbar, topParams)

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
