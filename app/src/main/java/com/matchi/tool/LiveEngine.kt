package com.matchi.tool

object LiveEngine {
    const val BINARY = "matchi-sampler"

    const val ENGINE_BINARY = "binary"
    const val ENGINE_SHELL = "shell"

    const val BINARY_TRIES = 2

    private val SAFE_PATH = Regex("^/[A-Za-z0-9_./-]{1,200}$")

    fun pathIsSafe(path: String): Boolean = SAFE_PATH.matches(path) && !path.contains("..")

    fun command(path: String, rounds: Int = LiveScript.MAX_ROUNDS, sleepSec: Int = 1): String? {
        if (!pathIsSafe(path)) return null
        return "exec '$path' -rounds ${rounds.coerceIn(1, 100_000)} -sleep ${sleepSec.coerceIn(1, 60)} -sys-every ${LiveScript.SYS_EVERY} </dev/null"
    }

    fun useBinary(enabled: Boolean, problem: String?): Boolean = enabled && problem == null
}
