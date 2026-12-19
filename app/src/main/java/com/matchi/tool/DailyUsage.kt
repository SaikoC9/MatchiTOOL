package com.matchi.tool

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object DailyUsage {
    private const val TAG = "DailyUsage"
    private const val MIN_CLOCK_MS = 1_700_000_000_000L

    private val lock = Any()
    private var cache: UsageDays? = null

    private fun file(ctx: Context) = File(ctx.filesDir, "usage_days.txt")

    private fun dayKey(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(ms))

    private fun load(ctx: Context): UsageDays = cache ?: (try { UsageDays.decode(file(ctx).readText()) } catch (_: java.io.FileNotFoundException) { UsageDays() } catch (e: Exception) { Quiet.note("DailyUsage.load", e); UsageDays() }).also { cache = it }

    private fun save(ctx: Context, d: UsageDays) {
        val f = file(ctx); val t = File(f.parentFile, f.name + ".tmp")
        try {
            t.writeText(d.encode())
            if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) LogCatcher.log("WARNING", TAG, "Could not save the daily usage file") }
        } catch (e: Exception) { LogCatcher.log("WARNING", TAG, "Could not save the daily usage file: ${e.message}") }
    }

    fun poll(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now < MIN_CLOCK_MS) return
        val o = JSONObject(ZteClient.call(ctx, "get", mapOf("multi_data" to "1", "cmd" to "monthly_rx_bytes,monthly_tx_bytes")))
        val rx = o.optString("monthly_rx_bytes").trim().toLongOrNull() ?: return
        val tx = o.optString("monthly_tx_bytes").trim().toLongOrNull() ?: return
        synchronized(lock) {
            val d = load(ctx)
            if (d.record(dayKey(now), down = tx, up = rx)) save(ctx, d)
        }
    }

    fun snapshot(ctx: Context): JSONObject {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        synchronized(lock) {
            for ((day, v) in load(ctx).days.descendingMap()) arr.put(JSONObject().put("d", day).put("down", v[0]).put("up", v[1]))
        }
        return JSONObject().put("tz", TimeZone.getDefault().id).put("today", dayKey(now)).put("keep", UsageDays.KEEP_DAYS).put("days", arr)
    }
}
