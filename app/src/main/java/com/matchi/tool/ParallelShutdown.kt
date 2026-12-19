package com.matchi.tool

internal object ParallelShutdown {
    fun run(timeoutMs: Long, jobs: List<Pair<String, () -> Unit>>, onError: (String, Exception) -> Unit): Int {
        val threads = jobs.map { (site, job) ->
            Thread({ try { job() } catch (e: Exception) { onError(site, e) } }, "matchi-stop-$site").apply { isDaemon = true; start() }
        }
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        for (t in threads) {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            if (left <= 0) break
            try { t.join(left) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
        }
        return threads.count { it.isAlive }
    }
}
