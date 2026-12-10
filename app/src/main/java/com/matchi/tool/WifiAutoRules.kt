package com.matchi.tool

/** What the watcher must do after one look at the router. */
enum class WifiAutoAction {
    NONE,
    RESCUE,
    TURN_OFF,
    /** Turn Wi-Fi on, then delete the state file. */
    TURN_ON,
    /** Delete the state file only; Wi-Fi is left as it is. */
    DROP_STATE,
}

class WifiAutoRules {
    companion object {
        const val ACTIVE_DEBOUNCE_MS = 15_000L
        const val IDLE_DEBOUNCE_MS = 5_000L
        const val BOOT_WAIT_MS = 45_000L
        const val SETTLE_MS = 15_000L
        /** After a failed change nothing is tried again for this long. */
        const val RETRY_MS = 30_000L
        const val UNREADABLE_MS = 20_000L
        const val MAX_RESCUES = 3
        const val TURN_ON_FAILS_BEFORE_RESCUE = 2
    }

    private var activeSince: Long? = null
    private var idleSince: Long? = null
    private var offSeen = false
    private var userOverride = false
    private var pausedUntil = 0L
    private var unreadableSince: Long? = null
    private var rescues = 0
    private var turnOnFails = 0
    private var retryUntil = 0L

    private fun resetCounters() { activeSince = null; idleSince = null; unreadableSince = null }

    fun evaluate(nowMs: Long, sinceBootMs: Long, enabled: Boolean, link: TetherLink, wifiOn: Boolean?, holdsState: Boolean): WifiAutoAction {
        if (!enabled) {
            resetCounters(); offSeen = false; userOverride = false
            if (nowMs < retryUntil) return WifiAutoAction.NONE
            return when {
                !holdsState -> WifiAutoAction.NONE
                wifiOn == true -> WifiAutoAction.DROP_STATE
                else -> WifiAutoAction.TURN_ON
            }
        }
        if (nowMs < pausedUntil) { resetCounters(); return WifiAutoAction.NONE }
        if (holdsState && wifiOn == false && sinceBootMs >= BOOT_WAIT_MS) offSeen = true
        if (!holdsState) offSeen = false
        if (link == TetherLink.IDLE && wifiOn == null && holdsState && sinceBootMs >= BOOT_WAIT_MS) {
            activeSince = null; idleSince = null
            val since = unreadableSince ?: nowMs.also { unreadableSince = it }
            return if (nowMs - since >= UNREADABLE_MS && rescues < MAX_RESCUES) WifiAutoAction.RESCUE else WifiAutoAction.NONE
        }
        if (link == TetherLink.UNKNOWN || wifiOn == null) { resetCounters(); return WifiAutoAction.NONE }
        unreadableSince = null

        if (link == TetherLink.ACTIVE) {
            idleSince = null
            val since = activeSince ?: nowMs.also { activeSince = it }
            if (nowMs - since < ACTIVE_DEBOUNCE_MS) return WifiAutoAction.NONE
            if (!wifiOn || userOverride) return WifiAutoAction.NONE
            if (!holdsState || !offSeen) return WifiAutoAction.TURN_OFF
            userOverride = true
            return WifiAutoAction.DROP_STATE
        }

        // IDLE
        activeSince = null
        if (sinceBootMs < BOOT_WAIT_MS) { idleSince = null; return WifiAutoAction.NONE }
        val since = idleSince ?: nowMs.also { idleSince = it }
        if (nowMs - since < IDLE_DEBOUNCE_MS) return WifiAutoAction.NONE
        userOverride = false
        if (!holdsState) return WifiAutoAction.NONE
        if (wifiOn) return WifiAutoAction.DROP_STATE
        return if (turnOnFails >= TURN_ON_FAILS_BEFORE_RESCUE && rescues < MAX_RESCUES) WifiAutoAction.RESCUE else WifiAutoAction.TURN_ON
    }

    /** The caller reports what happened to the action it ran. */
    fun result(action: WifiAutoAction, ok: Boolean, nowMs: Long) {
        resetCounters()
        if (action == WifiAutoAction.NONE) return
        if (action == WifiAutoAction.RESCUE) rescues++
        if (action == WifiAutoAction.TURN_ON) turnOnFails = if (ok) 0 else turnOnFails + 1
        pausedUntil = nowMs + if (ok) SETTLE_MS else RETRY_MS
        if (!ok) { retryUntil = pausedUntil; return }
        retryUntil = 0L
        when (action) {
            WifiAutoAction.TURN_OFF -> offSeen = true
            WifiAutoAction.TURN_ON -> { offSeen = false; rescues = 0 }
            WifiAutoAction.RESCUE -> { offSeen = false; rescues = 0; turnOnFails = 0 }
            WifiAutoAction.DROP_STATE -> offSeen = false
            WifiAutoAction.NONE -> {}
        }
    }
}
