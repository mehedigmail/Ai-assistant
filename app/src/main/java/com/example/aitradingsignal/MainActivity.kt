package com.example.aitradingsignal

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var signalText: TextView
    private lateinit var statusText: TextView
    private lateinit var historyText: TextView
    private var running = false

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun makeButton(label: String, onClick: () -> Unit): Button {
        val button = Button(this)
        button.text = label
        button.textSize = 12f
        button.isAllCaps = false
        button.setOnClickListener { onClick() }
        val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        params.setMargins(dp(2), 0, dp(2), 0)
        button.layoutParams = params
        return button
    }

    private fun captureTest() {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) {
            statusText.text = "Status: WebView not ready"
            return
        }

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        webView.draw(canvas)

        val halfHeight = h / 2
        val pixels = IntArray(w * halfHeight)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, halfHeight)

        var green = 0
        var red = 0
        for (p in pixels) {
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            if (g > r + 50 && g > b + 30) {
                green++
            } else if (r > g + 80 && r > b + 60) {
                red++
            }
        }
        bitmap.recycle()

        statusText.text = "Capture OK: ${w}x${h}, green=$green, red=$red"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#121212"))

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        )
        root.addView(webView)

        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setBackgroundColor(Color.parseColor("#121212"))
        panel.setPadding(dp(12), dp(8), dp(12), dp(8))

        signalText = TextView(this)
        signalText.text = "WAIT"
        signalText.textSize = 32f
        signalText.setTypeface(null, Typeface.BOLD)
        signalText.setTextColor(Color.parseColor("#FFC107"))
        signalText.gravity = Gravity.CENTER
        panel.addView(signalText)

        statusText = TextView(this)
        statusText.text = "Status: Stopped"
        statusText.textSize = 13f
        statusText.setTextColor(Color.parseColor("#9E9E9E"))
        statusText.gravity = Gravity.CENTER
        panel.addView(statusText)

        val buttonRow = LinearLayout(this)
        buttonRow.orientation = LinearLayout.HORIZONTAL
        buttonRow.setPadding(0, dp(8), 0, dp(8))

        buttonRow.addView(makeButton("Start") {
            running = true
            captureTest()
        })
        buttonRow.addView(makeButton("Stop") {
            running = false
            statusText.text = "Status: Stopped"
        })
        buttonRow.addView(makeButton("Refresh") {
            webView.reload()
        })
        buttonRow.addView(makeButton("Clear") {
            historyText.text = "History: empty"
        })
        panel.addView(buttonRow)

        historyText = TextView(this)
        historyText.text = "History: empty"
        historyText.textSize = 13f
        historyText.setTextColor(Color.parseColor("#E0E0E0"))

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(80)
        )
        scroll.addView(historyText)
        panel.addView(scroll)

        root.addView(panel)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        webView.loadUrl("https://quotex.io")
    }
}
