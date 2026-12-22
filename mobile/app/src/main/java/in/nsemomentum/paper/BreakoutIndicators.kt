package com.nsemomentum.paper

import java.time.Instant
import java.time.LocalTime

enum class BreakoutKind(val title: String, val rules: String) {
    DARVAS("Darvas Box", "A pivot high must exceed the preceding 3 highs and hold for 3 following candles. The box uses its high and the lowest low of those 4 candles. A completed close outside the box marks a breakout."),
    ORB("Opening Range", "The 09:15–09:30 IST candle defines the daily range. Later completed closes above its high or below its low mark breakouts."),
    FRACTAL("Fractal Bands", "Confirmed five-candle fractals define the bands. The centre high or low must exceed both neighbours on each side. Two following candles confirm each pivot."),
    SCALPER("Super Scalper", "Custom 15m variant. EMA 9/21 alignment, RSI 14 above 55 or below 45, and a close beyond EMA 21 ± ATR 14 mark momentum. RSI and ATR use Wilder smoothing.")
}
data class BreakoutReading(val signal: String, val reason: String, val upper: Double? = null, val lower: Double? = null)
object BreakoutIndicators {
    fun evaluate(kind: BreakoutKind, bars: List<Candle>, now: Instant): BreakoutReading {
        if (bars.isEmpty()) return BreakoutReading("UNAVAILABLE", "Refresh to load verified candles")
        if (bars.any { !PaperStrategy.validCandle(it) } || bars.zipWithNext().any { (a,b) -> a.timestamp >= b.timestamp })
            return BreakoutReading("UNAVAILABLE", "Invalid, duplicate or unordered candle history")
        if (bars.any { it.timestamp.plusSeconds(900) > now }) return BreakoutReading("UNAVAILABLE", "Incomplete candle supplied")
        if (bars.zipWithNext().any { (a,b) -> a.timestamp.atZone(MarketSession.ZONE).toLocalDate() == b.timestamp.atZone(MarketSession.ZONE).toLocalDate() && b.timestamp != a.timestamp.plusSeconds(900) })
            return BreakoutReading("UNAVAILABLE", "Missing intraday candles")
        val last = bars.last()
        val today = now.atZone(MarketSession.ZONE).toLocalDate()
        if (last.timestamp.atZone(MarketSession.ZONE).toLocalDate() != today || now >= last.timestamp.plusSeconds(1800))
            return BreakoutReading("STALE", "Latest completed candle is stale")
        return when (kind) {
            BreakoutKind.ORB -> {
                val opening = bars.singleOrNull { it.timestamp.atZone(MarketSession.ZONE).toLocalDate() == today && it.timestamp.atZone(MarketSession.ZONE).toLocalTime() == LocalTime.of(9,15) }
                if (opening == null) BreakoutReading("UNAVAILABLE", "Missing 09:15 opening candle")
                else if (last.timestamp == opening.timestamp) BreakoutReading("WAIT", "Opening range formed · waiting for next close", opening.high, opening.low)
                else band(last.close, opening.high, opening.low)
            }
            BreakoutKind.FRACTAL -> {
                var high: Double? = null
                var low: Double? = null
                // The signal candle cannot confirm the band against which it is evaluated.
                for (i in 2 until bars.size - 3) {
                    val others = listOf(bars[i-2], bars[i-1], bars[i+1], bars[i+2])
                    if (others.all { bars[i].high > it.high }) high = bars[i].high
                    if (others.all { bars[i].low < it.low }) low = bars[i].low
                }
                if (high == null || low == null) BreakoutReading("WAIT", "Waiting for confirmed upper and lower fractals", high, low)
                else band(last.close, high, low)
            }
            BreakoutKind.DARVAS -> {
                var high: Double? = null
                var low: Double? = null
                for (i in 3 until bars.size - 4) {
                    if ((i-3 until i).all { bars[i].high > bars[it].high } && (i+1..i+3).all { bars[it].high < bars[i].high }) {
                        high = bars[i].high
                        low = bars.subList(i, i+4).minOf { it.low }
                    }
                }
                if (high == null || low == null) BreakoutReading("WAIT", "Waiting for a confirmed Darvas box", high, low)
                else band(last.close, high, low)
            }
            BreakoutKind.SCALPER -> scalper(bars)
        }
    }
    private fun band(close: Double, high: Double, low: Double): BreakoutReading {
        if (high <= low) return BreakoutReading("WAIT", "Bands overlap · waiting for a valid range", high, low)
        return when {
            close > high -> BreakoutReading("BULLISH", "Completed close above upper band", high, low)
            close < low -> BreakoutReading("BEARISH", "Completed close below lower band", high, low)
            else -> BreakoutReading("WAIT", "Completed close inside range", high, low)
        }
    }
    private fun scalper(bars: List<Candle>): BreakoutReading {
        if (bars.size < 35) return BreakoutReading("WAIT", "At least 35 completed candles required")
        val closes = bars.map { it.close }
        val fast = PaperStrategy.ema(closes, 9).last()
        val slow = PaperStrategy.ema(closes, 21).last()
        val ranges = bars.zipWithNext { a,b -> maxOf(b.high-b.low, kotlin.math.abs(b.high-a.close), kotlin.math.abs(b.low-a.close)) }
        val changes = closes.zipWithNext { a,b -> b-a }
        fun wilder(values: List<Double>): Double {
            var value = values.take(14).average()
            for (next in values.drop(14)) value = (value*13+next)/14
            return value
        }
        val atr = wilder(ranges)
        val gain = wilder(changes.map { maxOf(it, 0.0) })
        val loss = wilder(changes.map { maxOf(-it, 0.0) })
        val rsi = if (loss == 0.0) if (gain == 0.0) 50.0 else 100.0 else 100-100/(1+gain/loss)
        val upper = slow+atr
        val lower = slow-atr
        val signal = when {
            fast > slow && rsi > 55 && closes.last() > upper -> "BULLISH"
            fast < slow && rsi < 45 && closes.last() < lower -> "BEARISH"
            else -> "WAIT"
        }
        return BreakoutReading(signal, "Custom EMA 9/21 · RSI 14 · ATR 14 bands", upper, lower)
    }
}
