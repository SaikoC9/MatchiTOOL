package com.matchi.tool

import org.json.JSONObject

object DoctorReport {
    class Parsed(val json: JSONObject, val checks: List<Doctor.Check>, val ok: Int, val warn: Int, val fail: Int, val skip: Int)

    fun parse(output: String): Parsed? {
        val text = Doctor.jsonIn(output) ?: return null
        return try {
            val j = JSONObject(text)
            val s = j.getJSONObject("summary")
            val arr = j.getJSONArray("checks")
            val checks = (0 until arr.length()).map { i ->
                val c = arr.getJSONObject(i)
                Doctor.Check(c.getString("id"), c.optString("title", c.getString("id")), c.getString("status"), c.optString("detail"), c.optString("hint"))
            }
            Parsed(j, checks, s.optInt("ok"), s.optInt("warn"), s.optInt("fail"), s.optInt("skip"))
        } catch (e: Exception) { Quiet.note("DoctorReport.parse", e); null }
    }

    fun section(p: Parsed): String = Doctor.summaryLine(p.ok, p.warn, p.fail, p.skip) + "\n" + Doctor.lines(p.checks)

    fun withExtra(p: Parsed, extra: List<Doctor.Check>): Parsed {
        val all = (p.checks + extra).sortedBy { Doctor.rank(it.id) }
        val arr = org.json.JSONArray()
        val old = p.json.getJSONArray("checks")
        for (c in all) {
            val own = (0 until old.length()).map { old.getJSONObject(it) }.firstOrNull { it.optString("id") == c.id && c in p.checks }
            arr.put(own ?: JSONObject().put("id", c.id).put("title", c.title).put("status", c.status).put("detail", c.detail).apply { if (c.hint.isNotBlank()) put("hint", c.hint) })
        }
        fun n(s: String) = all.count { it.status == s }
        val sum = JSONObject().put("ok", n("ok")).put("warn", n("warn")).put("fail", n("fail")).put("skip", n("skip"))
        val j = JSONObject(p.json.toString()).put("checks", arr).put("summary", sum)
        return Parsed(j, all, n("ok"), n("warn"), n("fail"), n("skip"))
    }
}
