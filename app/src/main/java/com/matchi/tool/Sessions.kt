package com.matchi.tool

import android.content.Context
import android.os.SystemClock

object Sessions {
    private const val KEY = "web_sessions"
    @Volatile private var instance: SessionStore? = null

    private fun store(c: Context): SessionStore {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            val sp = c.applicationContext.getSharedPreferences("matchi", Context.MODE_PRIVATE)
            sp.edit().remove("token").apply()
            val s = SessionStore(persist = { sp.edit().putString(KEY, it).apply() }, mono = SystemClock::elapsedRealtime)
            s.load(sp.getString(KEY, null))
            instance = s
            return s
        }
    }

    fun issue(c: Context): String = store(c).issue()
    fun validate(c: Context, token: String?, touch: Boolean = true): Boolean = store(c).validate(token, touch)
    fun ageMs(c: Context, token: String?): Long? = store(c).ageMs(token)
    fun revoke(c: Context, token: String?) = store(c).revoke(token)
    fun revokeAll(c: Context) = store(c).revokeAll()
    fun revokeAllExcept(c: Context, token: String?) = store(c).revokeAllExcept(token)
}
