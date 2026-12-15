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
import kotlin.math.sqrt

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

    private class Pending(val id: String, val label: String, val minute: Long)

    private val strategyIds = listOf("A", "B", "C", "D", "E", "F", "G", "H", "I", "J")
    private val strategyNames = mapOf(
        "A" to "Trend",
        "B" to "RSI reversal",
        "C" to "Streak reversal",
        "D" to "Follow last candle",
        "E" to "Opposite last candle",
        "F" to "Trend pullback",
        "G" to "Big candle reversal",
        "H" to "Big candle follow",
        "I" to "Range bounce",
        "J" to "Breakout"
    )

    // ---- Settings you can tune ----
    private val payout = 0.85            // broker payout, 0.85 = 85%
    private val minResults = 100         // results a strategy needs before it can be trusted
    private val captureStart = 50        // chart is read at :50, 10 seconds before the candle closes
    private val captureEnd = 55
    private val maxLossStreak = 3        // pause MAIN signals after this many losses in a row
    private val pauseMinutes = 15L
    private val allowUnproven = true     // give EARLY signals before any strategy is proven
    private val minVoteMargin = 2        // early signal needs this many more votes on one side
    private val chartTop = 0.10f         // chart area inside the WebView (fractions)
    private val chartBottom = 0.58f
    private val chartLeft = 0.14f

    private val breakeven: Double
        get() = 1.0 / (1.0 + payout)

    private var mainLossStreak = 0
    private var pauseUntilMinute = 0L
    private var captureMinute = 0L
    private var busy = false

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
            if (sec in captureStart..captureEnd && minute != lastCaptureMinute && !busy) {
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

    private fun timeText(minute: Long): String {
        return SimpleDateFormat("HH:mm", Locale.US).format(Date(minute * 60000))
    }

    private fun arrow(label: String): String {
        return when (label) {
            "UP" -> "▲"
            "DOWN" -> "▼"
            else -> "-"
        }
    }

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

    // Lower end of the 95% confidence range of the true win rate (Wilson interval).
    private fun wilsonLower(wins: Int, n: Int): Double {
        if (n == 0) return 0.0
        val z = 1.645
        val p = wins.toDouble() / n
        val z2 = z * z
        val denom = 1.0 + z2 / n
        val centre = p + z2 / (2.0 * n)
        val margin = z * sqrt((p * (1.0 - p) + z2 / (4.0 * n)) / n)
        return (centre - margin) / denom
    }

    private fun refreshStatus() {
        if (!running) {
            statusText.text = statusBase
            return
        }
        val sec = ((System.currentTimeMillis() / 1000) % 60).toInt()
        val wait = if (sec <= captureStart) captureStart - sec else 60 + captureStart - sec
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
            statsText.text = "Main: W $w  ·  L $l  ·  D $d  ·  no result yet"
        } else {
            val pct = w * 100.0 / total
            statsText.text = "Main: W $w  ·  L $l  ·  D $d  ·  " +
                String.format(Locale.US, "%.1f", pct) + "%  (breakeven " + String.format(Locale.US, "%.1f", breakeven * 100) + "%)"
        }
    }

    private fun windowStats(id: String): Pair<Int, Int> {
        val s = prefs().getString("res_$id", "") ?: ""
        var w = 0
        var l = 0
        for (ch in s) {
            if (ch == 'W') w++ else if (ch == 'L') l++
        }
        return Pair(w, l)
    }

    private fun recordWindow(id: String, ch: Char) {
        var s = (prefs().getString("res_$id", "") ?: "") + ch
        if (s.length > 300) {
            s = s.substring(s.length - 300)
        }
        prefs().edit().putString("res_$id", s).apply()
    }

    private fun scoreBlock(): String {
        val sb = StringBuilder("Strategy scores (last 300 results):\n")
        for (id in strategyIds) {
            val (w, l) = windowStats(id)
            val total = w + l
            val pct = if (total == 0) "-" else String.format(Locale.US, "%.0f%%", w * 100.0 / total)
            sb.append("$id ${strategyNames[id] ?: id}: $w/$total  $pct\n")
        }
        sb.append("\n")
        return sb.toString()
    }

    private fun loadHistoryLines(): List<String> {
        val saved = prefs().getString("history", "") ?: ""
        return if (saved.isEmpty()) emptyList() else saved.split("\n")
    }

    private fun addHistory(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val lines = ArrayList<String>(loadHistoryLines())
        lines.add(0, "$time  $text")
        while (lines.size > 400) {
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
        mainLossStreak = 0
        pauseUntilMinute = 0L
        refreshStats()
        setStatus("Score and history cleared")
    }

    private fun showHistory() {
        val lines = loadHistoryLines()
        val body = if (lines.isEmpty()) {
            "No signals yet. Press Start on the chart page."
        } else {
            lines.joinToString("\n")
        }
        AlertDialog.Builder(this)
            .setTitle("History (${lines.size})")
            .setMessage(scoreBlock() + body)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear history") { _, _ -> clearHistory() }
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Reset score and history?")
            .setMessage("All scores, results and the history list will be deleted.")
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
        message: String,
        note: String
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
        addHistory("SIGNAL  $symbol   $note")
    }

    private fun evaluatePending(candles: List<Candle>, minuteNow: Long) {
        val due = ArrayList<Pending>()
        for (p in pendingList) {
            if (minuteNow - p.minute >= 2L) due.add(p)
        }
        if (due.isEmpty()) return
        pendingList.removeAll(due)

        val minutes = ArrayList<Long>()
        for (p in due) {
            if (!minutes.contains(p.minute)) minutes.add(p.minute)
        }

        for (pm in minutes) {
            val tradeTime = timeText(pm + 1)
            val closeTime = timeText(pm + 2) + ":00"

            if (minuteNow - pm > 2L) {
                addHistory("RESULT  $tradeTime candle skipped (a check was missed)")
                continue
            }
            if (candles.size < 3) {
                addHistory("RESULT  $tradeTime candle unknown (too few candles)")
                continue
            }

            val c = candles[candles.size - 2]
            val flat = c.bodyBottom - c.bodyTop + 1 <= 2
            val letter = if (flat) "flat" else if (c.color == 1) "G" else "R"

            val parts = ArrayList<String>()
            for (p in due) {
                if (p.minute != pm) continue
                val outcome: Int
                if (flat) {
                    outcome = 0
                } else if ((p.label == "UP" && c.color == 1) || (p.label == "DOWN" && c.color == 2)) {
                    outcome = 1
                } else {
                    outcome = -1
                }
                val mark = if (outcome == 1) "✔" else if (outcome == -1) "✘" else "="

                if (p.id == "MAIN") {
                    if (outcome == 1) {
                        addCount("wins")
                        mainLossStreak = 0
                    } else if (outcome == -1) {
                        addCount("losses")
                        mainLossStreak++
                        if (mainLossStreak >= maxLossStreak) {
                            pauseUntilMinute = minuteNow + pauseMinutes
                            mainLossStreak = 0
                        }
                    } else {
                        addCount("draws")
                    }
                    parts.add("MAIN $mark")
                } else {
                    if (outcome == 1) {
                        recordWindow(p.id, 'W')
                    } else if (outcome == -1) {
                        recordWindow(p.id, 'L')
                    }
                    parts.add(p.id + mark)
                }
            }
            addHistory(
                "RESULT  $tradeTime candle $letter (closed $closeTime)  " +
                    parts.joinToString(" ")
            )
        }
        refreshStats()
    }

    // Early signal for the time before any strategy is proven: majority vote of the
    // strategies that are doing at least slightly better than a coin flip so far.
    private fun earlyVote(preds: Map<String, String>, forCandle: String): Pair<String, String>? {
        val pool = ArrayList<String>()
        for (id in strategyIds) {
            val (w, l) = windowStats(id)
            val cnt = w + l
            if (cnt >= 20 && w * 100.0 / cnt >= 52.0) pool.add(id)
        }
        val voters: List<String> = if (pool.size >= 2) pool else strategyIds
        var up = 0
        var down = 0
        for (id in voters) {
            val p = preds[id] ?: "WAIT"
            if (p == "UP") up++ else if (p == "DOWN") down++
        }
        if (abs(up - down) < minVoteMargin) return null
        val label = if (up > down) "UP" else "DOWN"
        return Pair(
            label,
            "Enter at $forCandle:00, 1 min  •  EARLY signal (unproven): $up up / $down down"
        )
    }

    private fun updateSignal(candles: List<Candle>, top: Int, minuteNow: Long) {
        // Every strategy now uses only CLOSED candles. The last candle is still forming.
        val closed = candles.subList(0, candles.size - 1)
        val n = closed.size
        if (n < 21) {
            showSignal(
                "WAIT", "-", "-", "-", candles.size,
                "Not enough candles (need 22 on screen)", "not enough candles"
            )
            return
        }

        val closeVals = ArrayList<Double>()
        val openVals = ArrayList<Double>()
        val highVals = ArrayList<Double>()
        val lowVals = ArrayList<Double>()
        for (c in closed) {
            val cy = if (c.color == 1) c.bodyTop else c.bodyBottom
            val oy = if (c.color == 1) c.bodyBottom else c.bodyTop
            closeVals.add(-(top + cy).toDouble())
            openVals.add(-(top + oy).toDouble())
            highVals.add(-(top + c.minY).toDouble())
            lowVals.add(-(top + c.maxY).toDouble())
        }
        val closes: List<Double> = closeVals

        val ema5 = ema(closes, 5)
        val ema13 = ema(closes, 13)
        val rsiValue = rsi(closes, 14)
        val trendUp = ema5 > ema13

        var moveSum = 0.0
        for (i in n - 14 until n) {
            moveSum += abs(closes[i] - closes[i - 1])
        }
        val avgMove = moveSum / 14.0
        val strength = if (avgMove > 0.0) abs(ema5 - ema13) / avgMove else 0.0
        val quiet = avgMove < 2.0

        val labelA = when {
            avgMove <= 0.0 -> "WAIT"
            strength < 0.3 -> "WAIT"
            ema5 > ema13 && rsiValue >= 50.0 && rsiValue <= 70.0 -> "UP"
            ema5 < ema13 && rsiValue <= 50.0 && rsiValue >= 30.0 -> "DOWN"
            else -> "WAIT"
        }

        val labelB = when {
            rsiValue <= 35.0 -> "UP"
            rsiValue >= 65.0 -> "DOWN"
            else -> "WAIT"
        }

        val last = closed[n - 1]
        val lastFlat = last.bodyBottom - last.bodyTop + 1 <= 2

        val labelD = if (lastFlat) "WAIT" else if (last.color == 1) "UP" else "DOWN"
        val labelE = if (lastFlat) "WAIT" else if (last.color == 1) "DOWN" else "UP"

        val sameThree = closed[n - 1].color == closed[n - 2].color &&
            closed[n - 2].color == closed[n - 3].color
        val labelC = if (sameThree) {
            if (closed[n - 1].color == 1) "DOWN" else "UP"
        } else {
            "WAIT"
        }

        val labelF = when {
            lastFlat -> "WAIT"
            trendUp && last.color == 2 -> "UP"
            !trendUp && last.color == 1 -> "DOWN"
            else -> "WAIT"
        }

        var bodySum = 0.0
        for (i in n - 14 until n) {
            bodySum += abs(closeVals[i] - openVals[i])
        }
        val avgBody = bodySum / 14.0
        val lastBody = abs(closeVals[n - 1] - openVals[n - 1])
        val big = avgBody > 0.0 && lastBody > 2.0 * avgBody
        val labelG = if (!big) "WAIT" else if (last.color == 1) "DOWN" else "UP"
        val labelH = if (!big) "WAIT" else if (last.color == 1) "UP" else "DOWN"

        var hi20 = highVals[n - 20]
        var lo20 = lowVals[n - 20]
        for (i in n - 20 until n) {
            if (highVals[i] > hi20) hi20 = highVals[i]
            if (lowVals[i] < lo20) lo20 = lowVals[i]
        }
        val lastClose = closeVals[n - 1]
        val labelI = if (hi20 > lo20) {
            val pos = (lastClose - lo20) / (hi20 - lo20)
            if (pos >= 0.9) "DOWN" else if (pos <= 0.1) "UP" else "WAIT"
        } else {
            "WAIT"
        }

        var hi10 = highVals[n - 11]
        var lo10 = lowVals[n - 11]
        for (i in n - 11 until n - 1) {
            if (highVals[i] > hi10) hi10 = highVals[i]
            if (lowVals[i] < lo10) lo10 = lowVals[i]
        }
        val labelJ = if (lastClose > hi10) "UP" else if (lastClose < lo10) "DOWN" else "WAIT"

        val preds = linkedMapOf(
            "A" to labelA,
            "B" to labelB,
            "C" to labelC,
            "D" to labelD,
            "E" to labelE,
            "F" to labelF,
            "G" to labelG,
            "H" to labelH,
            "I" to labelI,
            "J" to labelJ
        )

        // All strategies keep collecting results, even when they are not trusted yet.
        for (id in strategyIds) {
            val l = preds[id] ?: "WAIT"
            if (l != "WAIT") {
                pendingList.add(Pending(id, l, minuteNow))
            }
        }

        // A strategy is trusted only if the LOWER end of its confidence range
        // is above the break-even win rate (depends on broker payout).
        val qualified = ArrayList<String>()
        val lbMap = HashMap<String, Double>()
        var bestAnyId = ""
        var bestAnyLb = -1.0
        var bestAnyRate = 0.0
        var bestAnyN = 0
        var maxN = 0
        for (id in strategyIds) {
            val (w, l) = windowStats(id)
            val cnt = w + l
            if (cnt > maxN) maxN = cnt
            if (cnt >= 30) {
                val lb = wilsonLower(w, cnt)
                lbMap[id] = lb
                if (lb > bestAnyLb) {
                    bestAnyLb = lb
                    bestAnyId = id
                    bestAnyRate = w * 100.0 / cnt
                    bestAnyN = cnt
                }
                if (cnt >= minResults && lb >= breakeven) qualified.add(id)
            }
        }

        var upVotes = 0
        var downVotes = 0
        var refId = ""
        var refLb = -1.0
        var refRate = 0.0
        var refN = 0
        for (id in qualified) {
            val pred = preds[id] ?: "WAIT"
            if (pred == "WAIT") continue
            if (pred == "UP") upVotes++ else downVotes++
            val (w, l) = windowStats(id)
            val cnt = w + l
            val lb = lbMap[id] ?: 0.0
            if (lb > refLb) {
                refLb = lb
                refId = id
                refN = cnt
                refRate = w * 100.0 / cnt
            }
        }

        val forCandle = timeText(minuteNow + 1)
        var mainLabel = "WAIT"
        val message: String
        if (qualified.isEmpty()) {
            val early = if (allowUnproven) earlyVote(preds, forCandle) else null
            if (early != null) {
                mainLabel = early.first
                message = early.second
            } else if (bestAnyId.isNotEmpty()) {
                val rateText = String.format(Locale.US, "%.0f", bestAnyRate)
                val name = strategyNames[bestAnyId] ?: bestAnyId
                message = "Not proven yet. Best: $name $rateText% of $bestAnyN (needs a longer, stronger record)"
            } else {
                message = "Collecting data: $maxN/$minResults results so far"
            }
        } else if (upVotes == 0 && downVotes == 0) {
            message = "${qualified.size} proven strategies, no setup right now"
        } else if (upVotes > 0 && downVotes > 0) {
            message = "Proven strategies disagree ($upVotes up, $downVotes down)"
        } else {
            mainLabel = if (upVotes > 0) "UP" else "DOWN"
            val level = if (refN >= 200 && refLb >= breakeven + 0.03) "HIGH" else "MEDIUM"
            val rateText = String.format(Locale.US, "%.0f", refRate)
            val name = strategyNames[refId] ?: refId
            val agree = upVotes + downVotes
            message = "Enter at $forCandle:00, 1 min  •  evidence $level ($name $rateText% of $refN), $agree agree"
        }

        var finalMessage = message
        if (mainLabel != "WAIT" && minuteNow < pauseUntilMinute) {
            mainLabel = "WAIT"
            finalMessage = "Paused after $maxLossStreak losses in a row. Resumes at ${timeText(pauseUntilMinute)}"
        } else if (mainLabel != "WAIT" && quiet) {
            mainLabel = "WAIT"
            finalMessage = "Market too quiet, skipping this minute"
        }

        if (mainLabel == "UP" || mainLabel == "DOWN") {
            pendingList.add(Pending("MAIN", mainLabel, minuteNow))
        }

        val predLine = strategyIds.joinToString(" ") { id -> id + arrow(preds[id] ?: "WAIT") }
        val rsiText = String.format(Locale.US, "%.1f", rsiValue)
        val strengthText = String.format(Locale.US, "%.2f", strength)
        val trend = if (trendUp) "▲" else "▼"
        val note = "for $forCandle candle | $predLine | RSI $rsiText"

        showSignal(mainLabel, rsiText, trend, strengthText, candles.size, finalMessage, note)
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

    private class Detection(
        val candles: List<Candle>,
        val rejected: List<Rect>,
        val left: Int,
        val top: Int,
        val bw: Int,
        val bh: Int
    )

    // Returns false when the candle spacing shows a candle was probably missed or doubled.
    // A wrong candle count shifts every result by one candle, so such reads are skipped.
    private fun chartLooksComplete(candles: List<Candle>): Boolean {
        if (candles.size < 8) return true
        val diffs = ArrayList<Int>()
        for (i in 1 until candles.size) {
            diffs.add(candles[i].x - candles[i - 1].x)
        }
        val sorted = diffs.sorted()
        val median = sorted[sorted.size / 2].toDouble()
        if (median <= 0.0) return false
        val start = maxOf(0, diffs.size - 25)
        for (i in start until diffs.size) {
            if (diffs[i] > median * 1.6) return false
            if (diffs[i] < median * 0.5) return false
        }
        return true
    }

    private fun startCapture() {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) {
            setStatus("WebView not ready")
            return
        }
        busy = true
        captureMinute = System.currentTimeMillis() / 60000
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
                    busy = false
                    setStatus("Capture failed (code $result)")
                    addHistory("CHECK   capture failed")
                }
            }, Handler(Looper.getMainLooper()))
        } else {
            webView.draw(Canvas(bitmap))
            analyze(bitmap, w, h)
        }
    }

    // Heavy pixel work runs on a background thread so the screen never freezes.
    private fun analyze(bitmap: Bitmap, w: Int, h: Int) {
        Thread {
            val detection = try {
                detect(bitmap, w, h)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed || !running) return@runOnUiThread
                if (detection == null) {
                    setStatus("Chart read failed")
                    addHistory("CHECK   chart read failed")
                } else {
                    applyDetection(detection, w, h)
                }
            }
        }.start()
    }

    private fun detect(bitmap: Bitmap, w: Int, h: Int): Detection {
        val top = (h * chartTop).toInt()
        val bottom = (h * chartBottom).toInt()
        val left = (w * chartLeft).toInt()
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
                    val nb = cur - 1
                    if (!visited[nb] && mask[nb].toInt() == color) {
                        visited[nb] = true
                        stack[sp++] = nb
                    }
                }
                if (cx < bw - 1) {
                    val nb = cur + 1
                    if (!visited[nb] && mask[nb].toInt() == color) {
                        visited[nb] = true
                        stack[sp++] = nb
                    }
                }
                if (cy > 0) {
                    val nb = cur - bw
                    if (!visited[nb] && mask[nb].toInt() == color) {
                        visited[nb] = true
                        stack[sp++] = nb
                    }
                }
                if (cy < bh - 1) {
                    val nb = cur + bw
                    if (!visited[nb] && mask[nb].toInt() == color) {
                        visited[nb] = true
                        stack[sp++] = nb
                    }
                }
            }

            val width = maxX - minX + 1
            val height = maxY - minY + 1
            val isNormal = width in 1..40 && height >= 8 && count >= 8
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
                var cnt = 0
                for (x in c.minX..c.maxX) {
                    if (mask[y * bw + x].toInt() == c.color) cnt++
                }
                counts[y - c.minY] = cnt
                if (cnt > maxCount) maxCount = cnt
            }
            val threshold = maxOf(minOf(3, maxCount), (maxCount * 0.6f).toInt())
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

        return Detection(candles, rejectedBoxes, left, top, bw, bh)
    }

    private fun applyDetection(d: Detection, w: Int, h: Int) {
        val candles = d.candles
        val rejectedBoxes = d.rejected
        val left = d.left
        val top = d.top
        val bw = d.bw
        val bh = d.bh
        val minuteNow = captureMinute

        if (candles.isEmpty()) {
            showSignal(
                "WAIT", "-", "-", "-", 0,
                "No candles found. Open the chart page.", "no candles found"
            )
        } else if (!chartLooksComplete(candles)) {
            showSignal(
                "WAIT", "-", "-", "-", candles.size,
                "Chart read unreliable (a candle looks missing). Skipping this minute.",
                "unreliable read"
            )
        } else {
            evaluatePending(candles, minuteNow)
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

        val textPaint = Paint()
        textPaint.textSize = 30f
        textPaint.isFakeBoldText = true
        if (candles.size >= 2) {
            val f = candles[candles.size - 1]
            val r = candles[candles.size - 2]
            textPaint.color = Color.WHITE
            canvas.drawText("F", (left + f.x - 8).toFloat(), (top + f.minY - 8).toFloat(), textPaint)
            textPaint.color = Color.CYAN
            canvas.drawText("R", (left + r.x - 8).toFloat(), (top + r.minY - 8).toFloat(), textPaint)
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
                busy = false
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
