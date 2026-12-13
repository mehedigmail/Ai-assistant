package com.example.aitradingsignal

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val textView = TextView(this)
        textView.text = "AI Trading Signal\nBuild test OK"
        textView.textSize = 24f
        textView.setPadding(48, 96, 48, 48)

        setContentView(textView)
    }
}
