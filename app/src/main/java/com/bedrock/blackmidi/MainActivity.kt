        val selectBtn = Button(this).apply {
            text = "Select"
            setBackgroundColor(Color.parseColor("#D97706"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pianoRoll.currentTool = ToolMode.SELECT
                pianoRoll.invalidate()
            }
        }

        val deleteSelBtn = Button(this).apply {
            text = "Del Sel"
            setBackgroundColor(Color.parseColor("#B91C1C"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                pianoRoll.deleteSelected()
            }
        }

        toolbar.addView(selectBtn)
        toolbar.addView(deleteSelBtn)
        
