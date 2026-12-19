package com.matchi.tool

class ShellOutcome(val root: ShellResult, val result: ShellResult, val userMode: Boolean) {
    companion object {
        fun userOnly(r: ShellResult) = ShellOutcome(r, r, true)
    }
}

internal object ShellFallback {
    fun run(root: () -> ShellResult, isUserMode: (ShellResult) -> Boolean, user: () -> ShellResult): ShellOutcome {
        val r = root()
        if (!isUserMode(r)) return ShellOutcome(r, r, false)
        return ShellOutcome(r, user(), true)
    }
}
