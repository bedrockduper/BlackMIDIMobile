package com.bedrock.blackmidi

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    companion object {
        init {
            System.loadLibrary("blackmidi")
        }
    }

    external fun initAudioEngine(): Boolean

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initAudioEngine()

        val root = FrameLayout(this)
        val pianoRoll = PianoRollView(this)
        root.addView(pianoRoll)

        // Domino-style floating tool switcher (top-right)
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 24, 24, 16)
        }

        val pencilBtn = Button(this).apply {
            text = "Pencil"
            setBackgroundColor(Color.parseColor("#334155"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pianoRoll.currentTool = ToolMode.PENCIL
                pianoRoll.invalidate()
            }
        }

        val ribbonBtn = Button(this).apply {
            text = "Ribbon Art"
            setBackgroundColor(Color.parseColor("#0284C7"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pianoRoll.currentTool = ToolMode.RIBBON
                pianoRoll.invalidate()
            }
        }

        val clearBtn = Button(this).apply {
            text = "Clear"
            setBackgroundColor(Color.parseColor("#991B1B"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pianoRoll.notes.clear()
                pianoRoll.invalidate()
            }
        }

        toolbar.addView(pencilBtn)
        toolbar.addView(ribbonBtn)
        toolbar.addView(clearBtn)

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        )
        root.addView(toolbar, params)

        setContentView(root)
    }
}
