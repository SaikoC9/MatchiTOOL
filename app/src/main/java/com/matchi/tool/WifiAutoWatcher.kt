package com.matchi.tool

interface WifiAutoPort {
    fun link(): TetherLink
    /** Real read-back of the hotspot, null when it cannot be read. */
    fun wifiOn(): Boolean?
    fun hasState(): Boolean
    fun writeState(): Boolean
    fun clearState()
    fun wifiOff(): Boolean
    fun wifiOnAgain(): Boolean
    fun wifiRescue(): Boolean
    fun log(message: String)
}

class WifiAutoWatcher(private val port: WifiAutoPort, private val rules: WifiAutoRules = WifiAutoRules()) {
    companion object { const val ATTEMPTS = 3 }

    fun tick(nowMs: Long, sinceBootMs: Long, enabled: Boolean): WifiAutoAction {
        val holds = port.hasState()
        val action = rules.evaluate(nowMs, sinceBootMs, enabled, port.link(), port.wifiOn(), holds)
        when (action) {
            WifiAutoAction.NONE -> {}
            WifiAutoAction.TURN_OFF -> {
                val ok = (holds || port.writeState()) && attempt { port.wifiOff() }
                if (!ok) port.log("Wi-Fi could not be turned off (tethering is active)")
                rules.result(action, ok, nowMs)
            }
            WifiAutoAction.TURN_ON -> {
                val ok = attempt { port.wifiOnAgain() }
                if (ok) port.clearState() else port.log("Wi-Fi could not be turned back on")
                rules.result(action, ok, nowMs)
            }
            WifiAutoAction.RESCUE -> {
                val ok = port.wifiRescue()
                if (ok) port.clearState() else port.log("Wi-Fi could not be turned on by the fallback")
                rules.result(action, ok, nowMs)
            }
            WifiAutoAction.DROP_STATE -> {
                port.clearState()
                rules.result(action, true, nowMs)
            }
        }
        return action
    }

    private fun attempt(run: () -> Boolean): Boolean {
        repeat(ATTEMPTS) { if (run()) return true }
        return false
    }
}
