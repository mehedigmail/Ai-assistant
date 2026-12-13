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

    private fun detectCandles() {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) {
            statusText.text = "Status: WebView not ready"
            return
        }

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        webView.draw(Canvas(bitmap))

        val top = (h * 0.15f).toInt()
        val bottom = (h * 0.58f).toInt()
        val left = (w * 0.14f).toInt()
        val bw = w - left
        val bh = bottom - top

        val pixels = IntArray(bw * bh)
        bitmap.getPixels(pixels, 0, bw, left, top, bw, bh)
        bitmap.recycle()

        val mask = ByteArray(bw * bh)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            if (g > r + 50 && g > b + 30) {
                mask[i] = 1
            } else if (r > g + 80 && r > b + 60) {
                mask[i] = 2
            }
        }

        val visited = BooleanArray(bw * bh)
        val stack = IntArray(bw * bh)
        val foundX = ArrayList<Int>()
        val foundColor = ArrayList<Int>()

        for (start in mask.indices) {
            if (mask[start].toInt() == 0 || visited[start]) continue

            val color = mask[start].toInt()
            var sp = 0
            stack[sp++] = start
            visited[start] = true

            var minX = bw
            var maxX = 0
            var minY = bh
            var maxY = 0
            var count = 0

            while (sp > 0) {
                val cur = stack[--sp]
                val cx = cur % bw
                val cy = cur / bw
                count++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                if (cx > 0) {
                    val n = cur - 1
                    if (!visited[n] && mask[n].toInt() == color) {
                        visited[n] = true
                        stack[sp++] = n
                    }
                }
                if (cx < bw - 1) {
                    val n = cur + 1
                    if (!visited[n] && mask[n].toInt() == color) {
                        visited[n] = true
                        stack[sp++] = n
                    }
                }
                if (cy > 0) {
                    val n = cur - bw
                    if (!visited[n] && mask[n].toInt() == color) {
                        visited[n] = true
                        stack[sp++] = n
                    }
                }
                if (cy < bh - 1) {
                    val n = cur + bw
                    if (!visited[n] && mask[n].toInt() == color) {
                        visited[n] = true
                        stack[sp++] = n
                    }
                }
            }

            val width = maxX - minX + 1
            val height = maxY - minY + 1
            if (width in 3..40 && height >= 8 && count >= 20) {
                foundX.add((minX + maxX) / 2)
                foundColor.add(color)
            }
        }

        val order = foundX.indices.sortedBy { foundX[it] }
        val letters = ArrayList<String>()
        var lastX = -100
        var lastColor = 0
        for (idx in order) {
            val x = foundX[idx]
            val c = foundColor[idx]
            if (c == lastColor && x - lastX < 8) continue
            letters.add(if (c == 1) "G" else "R")
            lastX = x
            lastColor = c
        }

        if (letters.isEmpty()) {
            statusText.text = "No candles found. Open the chart page and close banners."
        } else {
            val lastTwelve = letters.takeLast(12)
            statusText.text = "Candles found: ${letters.size}\nLast: ${lastTwelve.joinToString(" ")}"
        }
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
            detectCandles()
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
