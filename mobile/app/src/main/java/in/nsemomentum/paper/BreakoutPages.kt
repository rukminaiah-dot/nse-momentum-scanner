package com.nsemomentum.paper

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import java.time.Instant


@Composable fun BreakoutPages(stocks: List<Stock>, token: String?, feed: CandleFeed, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selected by rememberSaveable { mutableStateOf(BreakoutKind.DARVAS.name) }
    val kind = BreakoutKind.valueOf(selected)
    val keys = stocks.map { it.instrumentKey }
    var rows by remember(keys, token) { mutableStateOf<List<BreakoutStock>>(emptyList()) }
    var loading by remember(keys, token) { mutableStateOf(false) }
    var updated by remember(keys, token) { mutableStateOf<Instant?>(null) }
    var clock by remember { mutableStateOf(Instant.now()) }
    var request by remember { mutableStateOf(0) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var status by remember(keys, token) { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { clock = Instant.now(); kotlinx.coroutines.delay(1000) } }
    LaunchedEffect(keys, token, request) {
        if (stocks.isEmpty() || token.isNullOrBlank()) return@LaunchedEffect
        loading = true
        loadJob = currentCoroutineContext()[Job]
        rows = stocks.map { BreakoutStock(it, emptyList(), loading = true) }
        status = "Checking 0 / ${stocks.size} stocks"
        try {
            withTimeout(180_000) {
                loadBreakoutStocks(stocks, feed, load = { shared, stock ->
                    withContext(Dispatchers.IO) {
                        CandleDatabase(context.applicationContext).use { database ->
                            val history = breakoutHistory(shared, token, stock, Instant.now(), database.bars(stock.instrumentKey))
                            database.save(stock.instrumentKey, history.bars)
                            history
                        }
                    }
                }, onRow = { result ->
                    rows = rows.map { if (it.stock.instrumentKey == result.stock.instrumentKey) result else it }
                    val completed = rows.count { !it.loading }
                    status = "Checked $completed / ${stocks.size} · ${result.stock.symbol}"
                    updated = Instant.now()
                    DiagnosticLog.event("BREAKOUT_LOAD", result.error ?: "READY",
                        "completed=$completed total=${stocks.size} bars=${result.bars.size}", result.stock.symbol)
                })
            }
            status = "Finished ${rows.size} stocks · ${rows.count { it.error != null }} unavailable"
        } catch (timeout: TimeoutCancellationException) {
            rows = rows.map { if (it.loading) it.copy(loading = false, error = "REFRESH_TIMED_OUT") else it }
            status = "Refresh timed out after 3 minutes · completed results retained · tap Refresh to retry"
        } finally {
            loading = false
            loadJob = null
        }
    }
    Column(modifier.fillMaxSize()) {
        Text("Breakout & intraday", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BreakoutKind.entries.forEach { entry ->
                FilterChip(selected = entry == kind, onClick = { selected = entry.name }, label = { Text(entry.title) })
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(kind.title, style = MaterialTheme.typography.titleLarge)
                Text(kind.rules, style = MaterialTheme.typography.bodySmall)
                if (kind == BreakoutKind.SCALPER) Text("Custom implementation · parameters shown above", style = MaterialTheme.typography.labelMedium)
                Text("15m completed candles · analysis signals", style = MaterialTheme.typography.labelMedium)
                Button(enabled = !loading && !token.isNullOrBlank() && stocks.isNotEmpty(), onClick = { request++ }) {
                    Text(if (loading) "Loading verified candles…" else "Refresh candles")
                }
                Text(status, style = MaterialTheme.typography.bodySmall)
                if (loading) TextButton(onClick = {
                    rows = rows.map { if (it.loading) it.copy(loading = false, error = "LOAD_CANCELLED") else it }
                    status = "Refresh cancelled · completed results retained"
                    loadJob?.cancel()
                }) { Text("Cancel loading") }
                updated?.let { Text("Updated ${compactTime(it)}", style = MaterialTheme.typography.labelSmall) }
                if (token.isNullOrBlank()) Text("Save your Upstox data token in Settings to load candles.")
                if (stocks.isEmpty()) Text("Select NSE stocks in My 40 to view these pages.")
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            items(rows, key = { it.stock.instrumentKey }) { row ->
                val reading = if (row.loading) BreakoutReading("LOADING", "Fetching verified candles…")
                    else if (row.error != null) BreakoutReading("UNAVAILABLE", row.error)
                    else BreakoutIndicators.evaluate(kind, row.bars, clock)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(row.stock.symbol, style = MaterialTheme.typography.titleMedium)
                        Text(reading.signal, color = when (reading.signal) { "BULLISH" -> Color(0xFF008C69); "BEARISH" -> Color(0xFFD04E5A); else -> MaterialTheme.colorScheme.onSurfaceVariant })
                        Text(reading.reason, style = MaterialTheme.typography.bodySmall)
                        row.historyNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (row.bars.isNotEmpty()) Text("Verified recent candles · ${row.bars.size}", style = MaterialTheme.typography.labelSmall)
                        if (row.bars.isNotEmpty()) {
                            BreakoutChart(row.bars.takeLast(40), reading)
                            Text("Close ${compactPrice(row.bars.last().close)} · ${compactTime(row.bars.last().timestamp.plusSeconds(900))}", style = MaterialTheme.typography.labelSmall)
                        }
                        Text("Upper ${compactPrice(reading.upper)} · Lower ${compactPrice(reading.lower)}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable private fun BreakoutChart(bars: List<Candle>, reading: BreakoutReading) {
    Canvas(Modifier.fillMaxWidth().height(170.dp).background(Color(0xFF0C1818))) {
        val values = bars.flatMap { listOf(it.high, it.low) } + listOfNotNull(reading.upper, reading.lower)
        val low = values.minOrNull() ?: return@Canvas
        val high = values.maxOrNull() ?: return@Canvas
        val span = (high-low).coerceAtLeast(high*0.001).coerceAtLeast(0.01)
        fun y(price: Double) = (size.height*0.9 - (price-low)/span*size.height*0.8).toFloat()
        val step = size.width/bars.size
        bars.forEachIndexed { index, candle ->
            val x = step*(index+0.5f)
            val color = if (candle.close >= candle.open) Color(0xFF25D5A4) else Color(0xFFEC6873)
            drawLine(color, Offset(x,y(candle.high)), Offset(x,y(candle.low)), 1.dp.toPx())
            drawLine(color, Offset(x,y(candle.open)), Offset(x,y(candle.close)), step*0.6f)
        }
        listOfNotNull(reading.upper, reading.lower).forEach { price ->
            drawLine(Color(0xFFFFCA68), Offset(0f,y(price)), Offset(size.width,y(price)), 1.dp.toPx())
        }
    }
}
