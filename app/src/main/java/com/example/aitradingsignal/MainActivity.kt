package com.example.aitradingsignal

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private class Candle(
        var x: Int,
        val color: Int,
        var minX: Int,
        var maxX: Int,
        var minY: Int,
        var maxY: Int
    ) {
        var bodyTop: Int = 0
        var bodyBottom: Int = 0
    }

    private class Pending(val label: String, val minute: Long)

    private lateinit var webView: WebView
    private lateinit var overlay: ImageView
    private lateinit var signalCard: LinearLayout
    private lateinit var signalText: TextView
    private lateinit var statusText: TextView
    private lateinit var statsText: TextView
    private lateinit var chipRsi: TextView
    private lateinit var chipTrend: TextView
    private lateinit var chipPower: TextView
    private lateinit var chipCandles: TextView

    private var running = false
    private val pendingList = ArrayList<Pending>()
    private var statusBase = ""
    private var lastCaptureMinute = -1L

    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val sec = ((now / 1000) % 60).toInt()
            val minute = now / 60000
            if (sec in 48..53 && minute != lastCaptureMinute) {
                lastCaptureMinute = minute
                startCapture()
            }
            refreshStatus()
            handler.postDelayed(this, 500)
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun prefs() = getSharedPreferences("signal_prefs", MODE_PRIVATE)

    private fun roundBg(
        fill: String,
        radiusDp: Int,
        strokeColor: String? = null,
        strokeDp: Int = 0
    ): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(radiusDp).toFloat()
        d.setColor(Color.parseColor(fill))
        if (strokeColor != null) {
            d.setStroke(dp(strokeDp), Color.parseColor(strokeColor))
        }
        return d
    }

    private fun makeButton(label: String, fill: String, onClick: () -> Unit): Button {
        val button = Button(this)
        button.text = label
        button.textSize = 11f
        button.isAllCaps = false
        button.setTextColor(Color.WHITE)
        button.setTypeface(null, Typeface.BOLD)
        button.setPadding(0, 0, 0, 0)
        button.background = roundBg(fill, 12)
        button.stateListAnimator = null
        button.setOnClickListener { onClick() }
        val params = LinearLayout.LayoutParams(0, dp(42), 1f)
        params.setMargins(dp(3), 0, dp(3), 0)
        button.layoutParams = params
        return button
    }

    private fun makeChip(initial: String): TextView {
        val chip = TextView(this)
        chip.text = initial
        chip.textSize = 11f
        chip.setTextColor(Color.parseColor("#CFD8DC"))
        chip.gravity = Gravity.CENTER
        chip.setPadding(dp(2), dp(5), dp(2), dp(5))
        chip.background = roundBg("#1E2A35", 10)
        val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        params.setMargins(dp(3), 0, dp(3), 0)
        chip.layoutParams = params
        return chip
    }

    private fun ema(values: List<Double>, period: Int): Double {
        val k = 2.0 / (period + 1)
        var e = values[0]
        for (i in 1 until values.size) {
            e = values[i] * k + e * (1 - k)
        }
        return e
    }

    private fun rsi(values: List<Double>, period: Int): Double {
        var gain = 0.0
        var loss = 0.0
        for (i in 1..period) {
            val d = values[i] - values[i - 1]
            if (d > 0) gain += d else loss -= d
        }
        var avgGain = gain / period
        var avgLoss = loss / period
        for (i in period + 1 until values.size) {
            val d = values[i] - values[i - 1]
            val g = if (d > 0) d else 0.0
            val l = if (d < 0) -d else 0.0
            avgGain = (avgGain * (period - 1) + g) / period
            avgLoss = (avgLoss * (period - 1) + l) / period
        }
        if (avgLoss == 0.0) return 100.0
        val rs = avgGain / avgLoss
        return 100.0 - 100.0 / (1.0 + rs)
    }

    private fun refreshStatus() {
        if (!running) {
            statusText.text = statusBase
            return
        }
        val sec = ((System.currentTimeMillis() / 1000) % 60).toInt()
        val wait = if (sec <= 48) 48 - sec else 108 - sec
        statusText.text = "$statusBase  •  next check in ${wait}s"
    }

    private fun setStatus(message: String) {
        statusBase = message
        refreshStatus()
    }

    private fun refreshStats() {
        val p = prefs()
        val w = p.getInt("wins", 0)
        val l = p.getInt("losses", 0)
        val d = p.getInt("draws", 0)
        val total = w + l
        if (total == 0) {
            statsText.text = "W $w  ·  L $l  ·  D $d  ·  no result yet"
        } else {
            val pct = w * 100.0 / total
            statsText.text = "W $w  ·  L $l  ·  D $d  ·  " +
                String.format(Locale.US, "%.1f", pct) + "%  (need 57%+)"
        }
    }

    private fun loadHistoryLines(): List<String> {
        val saved = prefs().getString("history", "") ?: ""
        return if (saved.isEmpty()) emptyList() else saved.split("\n")
    }

    private fun addHistory(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val lines = ArrayList<String>(loadHistoryLines())
        lines.add(0, "$time  $text")
        while (lines.size > 200) {
            lines.removeAt(lines.size - 1)
        }
        prefs().edit().putString("history", lines.joinToString("\n")).apply()
    }

    private fun addCount(key: String) {
        val p = prefs()
        p.edit().putInt(key, p.getInt(key, 0) + 1).apply()
    }

    private fun clearHistory() {
        prefs().edit().remove("history").apply()
        setStatus("History cleared")
    }

    private fun resetAll() {
        prefs().edit().clear().apply()
        pendingList.clear()
        refreshStats()
        setStatus("Score and history cleared")
    }

    private fun showHistory() {
        val lines = loadHistoryLines()
        val text = if (lines.isEmpty()) {
            "No signals yet. Press Start on the chart page."
        } else {
            lines.joinToString("\n")
        }
        AlertDialog.Builder(this)
            .setTitle("History (${lines.size})")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear history") { _, _ -> clearHistory() }
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Reset score and history?")
            .setMessage("Wins, losses, draws and the history list will be deleted.")
            .setPositiveButton("Yes, reset") { _, _ -> resetAll() }
            .setNegativeButton("No", null)
            .show()
    }

    private fun showSignal(
        label: String,
        rsiText: String,
        trend: String,
        powerText: String,
        count: Int,
        message: String
    ) {
        val color: String
        val symbol: String
        when (label) {
            "UP" -> {
                color = "#00E676"
                symbol = "▲ UP"
            }
            "DOWN" -> {
                color = "#FF5252"
                symbol = "▼ DOWN"
            }
            else -> {
                color = "#FFC107"
                symbol = "● WAIT"
            }
        }
        signalText.text = symbol
        signalText.setTextColor(Color.parseColor(color))
        signalCard.background = roundBg("#161E26", 18, color, 2)
        chipRsi.text = "RSI $rsiText"
        chipTrend.text = "Trend $trend"
        chipPower.text = "Power $powerText"
        chipCandles.text = "Candles $count"
        setStatus(message)
        addHistory("SIGNAL  $symbol   RSI $rsiText   $count candles")
    }

    private fun evaluatePending(candles: List<Candle>, minuteNow: Long) {
        val iterator = pendingList.iterator()
        while (iterator.hasNext()) {
            val p = iterator.next()
            val diff = minuteNow - p.minute
            if (diff < 2L) continue
            iterator.remove()

            val arrow = if (p.label == "UP") "▲ UP" else "▼ DOWN"
            if (diff > 2L) {
                addHistory("RESULT  skipped ($arrow)  a check was missed")
                continue
            }
            if (candles.size < 3) {
                addHistory("RESULT  unknown ($arrow)  too few candles")
                continue
            }

            val c = candles[candles.size - 2]
            val tradeTime = SimpleDateFormat("HH:mm", Locale.US)
                .format(Date((p.minute + 1) * 60000))
            val bodyHeight = c.bodyBottom - c.bodyTop + 1
            val letter = if (c.color == 1) "G" else "R"

            if (bodyHeight <= 2) {
                addCount("draws")
                addHistory("RESULT  = DRAW ($arrow, $tradeTime candle flat)")
            } else {
                val win = (p.label == "UP" && c.color == 1) ||
                    (p.label == "DOWN" && c.color == 2)
                if (win) {
                    addCount("wins")
                    addHistory("RESULT  ✔ WIN ($arrow, $tradeTime candle $letter)")
                } else {
                    addCount("losses")
                    addHistory("RESULT  ✘ LOSS ($arrow, $tradeTime candle $letter)")
                }
            }
        }
        refreshStats()
    }

    private fun updateSignal(candles: List<Candle>, top: Int, minuteNow: Long) {
        if (candles.size < 21) {
            showSignal("WAIT", "-", "-", "-", candles.size, "Not enough candles (need 21)")
            return
        }

        val closes = ArrayList<Double>()
        for (c in candles) {
            val closeY = if (c.color == 1) c.bodyTop else c.bodyBottom
            closes.add(-(top + closeY).toDouble())
        }

        val ema5 = ema(closes, 5)
        val ema13 = ema(closes, 13)
        val rsiValue = rsi(closes, 14)

        var moveSum = 0.0
        val start = closes.size - 14
        for (i in start until closes.size) {
            moveSum += abs(closes[i] - closes[i - 1])
        }
        val avgMove = moveSum / 14.0
        val strength = if (avgMove > 0.0) abs(ema5 - ema13) / avgMove else 0.0

        val label = when {
            avgMove <= 0.0 -> "WAIT"
            strength < 0.3 -> "WAIT"
            ema5 > ema13 && rsiValue >= 50.0 && rsiValue <= 70.0 -> "UP"
            ema5 < ema13 && rsiValue <= 50.0 && rsiValue >= 30.0 -> "DOWN"
            else -> "WAIT"
        }

        if (label == "UP" || label == "DOWN") {
            pendingList.add(Pending(label, minuteNow))
        }

        val rsiText = String.format(Locale.US, "%.1f", rsiValue)
        val strengthText = String.format(Locale.US, "%.2f", strength)
        val trend = if (ema5 > ema13) "▲" else "▼"

        showSignal(
            label, rsiText, trend, strengthText, candles.size,
            "Signal for the next 1-minute candle"
        )
    }

    private fun keepRegular(list: List<Candle>, dropped: MutableList<Candle>): List<Candle> {
        if (list.size < 6) return list
        val diffs = ArrayList<Int>()
        for (i in 1 until list.size) {
            val d = list[i].x - list[i - 1].x
            if (d in 6..80) diffs.add(d)
        }
        if (diffs.size < 4) return list
        diffs.sort()
        val spacing = diffs[diffs.size / 2].toDouble()
        val low = spacing * 0.75
        val high = spacing * 1.3
        val result = ArrayList<Candle>()
        for (i in list.indices) {
            var ok = false
            for (j in list.indices) {
                if (i == j) continue
                val d = abs(list[i].x - list[j].x).toDouble()
                if (d >= low && d <= high) {
                    ok = true
                    break
                }
            }
            if (ok) result.add(list[i]) else dropped.add(list[i])
        }
        return result
    }

    private fun startCapture() {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) {
            setStatus("WebView not ready")
            return
        }
        overlay.visibility = View.INVISIBLE
        overlay.postDelayed({ captureNow(w, h) }, 150)
    }

    private fun captureNow(w: Int, h: Int) {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val loc = IntArray(2)
            webView.getLocationInWindow(loc)
            val rect = Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
            PixelCopy.request(window, rect, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    analyze(bitmap, w, h)
                } else {
                    setStatus("Capture failed (code $result)")
                    addHistory("CHECK   capture failed")
                }
            }, Handler(Looper.getMainLooper()))
        } else {
            webView.draw(Canvas(bitmap))
            analyze(bitmap, w, h)
        }
    }

    private fun analyze(bitmap: Bitmap, w: Int, h: Int) {
        val top = (h * 0.10f).toInt()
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
        val candidates = ArrayList<Candle>()
        val rejectedBoxes = ArrayList<Rect>()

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
            val isNormal = width in 3..40 && height >= 8 && count >= 20
            val isFlat = width in 6..40 && height in 2..7 && count >= 30
            if (isNormal || isFlat) {
                candidates.add(Candle((minX + maxX) / 2, color, minX, maxX, minY, maxY))
            } else if (count >= 20) {
                rejectedBoxes.add(Rect(left + minX, top + minY, left + maxX, top + maxY))
            }
        }

        candidates.sortBy { it.x }

        val merged = ArrayList<Candle>()
        for (c in candidates) {
            val last = if (merged.isEmpty()) null else merged[merged.size - 1]
            if (last != null && last.color == c.color && c.x - last.x < 3) {
                last.minX = minOf(last.minX, c.minX)
                last.maxX = maxOf(last.maxX, c.maxX)
                last.minY = minOf(last.minY, c.minY)
                last.maxY = maxOf(last.maxY, c.maxY)
            } else {
                merged.add(c)
            }
        }

        val dropped = ArrayList<Candle>()
        val candles = keepRegular(merged, dropped)
        for (c in dropped) {
            rejectedBoxes.add(Rect(left + c.minX, top + c.minY, left + c.maxX, top + c.maxY))
        }

        for (c in candles) {
            val rows = c.maxY - c.minY + 1
            val counts = IntArray(rows)
            var maxCount = 0
            for (y in c.minY..c.maxY) {
                var n = 0
                for (x in c.minX..c.maxX) {
                    if (mask[y * bw + x].toInt() == c.color) n++
                }
                counts[y - c.minY] = n
                if (n > maxCount) maxCount = n
            }
            val threshold = maxOf(3, (maxCount * 0.6f).toInt())
            var bTop = -1
            var bBottom = -1
            for (i in 0 until rows) {
                if (counts[i] >= threshold) {
                    if (bTop == -1) bTop = i
                    bBottom = i
                }
            }
            if (bTop == -1) {
                c.bodyTop = c.minY
                c.bodyBottom = c.maxY
            } else {
                c.bodyTop = c.minY + bTop
                c.bodyBottom = c.minY + bBottom
            }
        }

        val minuteNow = System.currentTimeMillis() / 60000
        evaluatePending(candles, minuteNow)
        if (candles.isEmpty()) {
            showSignal("WAIT", "-", "-", "-", 0, "No candles found. Open the chart page.")
        } else {
            updateSignal(candles, top, minuteNow)
        }

        val overlayBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(overlayBitmap)

        val framePaint = Paint()
        framePaint.style = Paint.Style.STROKE
        framePaint.strokeWidth = 3f
        framePaint.color = Color.YELLOW
        canvas.drawRect(
            left.toFloat(), top.toFloat(), (left + bw).toFloat(), (top + bh).toFloat(), framePaint
        )

        val rejectedPaint = Paint()
        rejectedPaint.style = Paint.Style.STROKE
        rejectedPaint.strokeWidth = 2f
        rejectedPaint.color = Color.MAGENTA
        for (box in rejectedBoxes) {
            canvas.drawRect(box, rejectedPaint)
        }

        val closePaint = Paint()
        closePaint.style = Paint.Style.FILL
        closePaint.color = Color.WHITE
        val openPaint = Paint()
        openPaint.style = Paint.Style.FILL
        openPaint.color = Color.parseColor("#FF9800")

        for (c in candles) {
            val closeY = if (c.color == 1) c.bodyTop else c.bodyBottom
            val openY = if (c.color == 1) c.bodyBottom else c.bodyTop
            val px = (left + c.x).toFloat()
            canvas.drawCircle(px, (top + openY).toFloat(), 3f, openPaint)
            canvas.drawCircle(px, (top + closeY).toFloat(), 3f, closePaint)
        }

        overlay.setImageBitmap(overlayBitmap)
        overlay.visibility = View.VISIBLE
        overlay.postDelayed({
            if (running) overlay.visibility = View.GONE
        }, 8000)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#0F1419"))

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()

        overlay = ImageView(this)
        overlay.scaleType = ImageView.ScaleType.FIT_XY
        overlay.isClickable = false
        overlay.visibility = View.GONE

        val container = FrameLayout(this)
        container.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        )
        container.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        container.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(container)

        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setBackgroundColor(Color.parseColor("#0F1419"))
        panel.setPadding(dp(10), dp(8), dp(10), dp(8))

        signalCard = LinearLayout(this)
        signalCard.orientation = LinearLayout.VERTICAL
        signalCard.gravity = Gravity.CENTER_HORIZONTAL
        signalCard.setPadding(dp(10), dp(6), dp(10), dp(8))
        signalCard.background = roundBg("#161E26", 18, "#FFC107", 2)

        signalText = TextView(this)
        signalText.text = "● WAIT"
        signalText.textSize = 30f
        signalText.setTypeface(null, Typeface.BOLD)
        signalText.setTextColor(Color.parseColor("#FFC107"))
        signalText.gravity = Gravity.CENTER
        signalCard.addView(signalText)

        val chipRow = LinearLayout(this)
        chipRow.orientation = LinearLayout.HORIZONTAL
        chipRsi = makeChip("RSI -")
        chipTrend = makeChip("Trend -")
        chipPower = makeChip("Power -")
        chipCandles = makeChip("Candles -")
        chipRow.addView(chipRsi)
        chipRow.addView(chipTrend)
        chipRow.addView(chipPower)
        chipRow.addView(chipCandles)
        val chipParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        chipParams.topMargin = dp(4)
        chipRow.layoutParams = chipParams
        signalCard.addView(chipRow)

        statsText = TextView(this)
        statsText.textSize = 13f
        statsText.setTypeface(null, Typeface.BOLD)
        statsText.setTextColor(Color.parseColor("#B0BEC5"))
        statsText.gravity = Gravity.CENTER
        val statsParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        statsParams.topMargin = dp(6)
        statsText.layoutParams = statsParams
        signalCard.addView(statsText)

        statusText = TextView(this)
        statusText.textSize = 11f
        statusText.setTextColor(Color.parseColor("#90A4AE"))
        statusText.gravity = Gravity.CENTER
        val statusParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        statusParams.topMargin = dp(2)
        statusText.layoutParams = statusParams
        signalCard.addView(statusText)

        val cardParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        cardParams.bottomMargin = dp(8)
        signalCard.layoutParams = cardParams
        panel.addView(signalCard)

        val buttonRow = LinearLayout(this)
        buttonRow.orientation = LinearLayout.HORIZONTAL

        buttonRow.addView(makeButton("Start", "#2E7D32") {
            if (!running) {
                running = true
                lastCaptureMinute = -1L
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setStatus("Auto mode ON")
                handler.post(ticker)
            }
        })
        buttonRow.addView(makeButton("Stop", "#C62828") {
            running = false
            handler.removeCallbacks(ticker)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            overlay.visibility = View.GONE
            pendingList.clear()
            setStatus("Stopped")
        })
        buttonRow.addView(makeButton("Refresh", "#455A64") {
            webView.reload()
        })
        buttonRow.addView(makeButton("Clear", "#37474F") {
            confirmReset()
        })
        buttonRow.addView(makeButton("History", "#1565C0") {
            showHistory()
        })
        panel.addView(buttonRow)

        root.addView(panel)
        setContentView(root)

        refreshStats()
        setStatus("Stopped. Open the chart page and press Start.")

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

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }
}
