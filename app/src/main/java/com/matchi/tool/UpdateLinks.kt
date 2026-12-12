package com.matchi.tool

internal object UpdateLinks {
    private val HOSTS = setOf(
        "github.com", "api.github.com", "objects.githubusercontent.com",
        "release-assets.githubusercontent.com", "github-releases.githubusercontent.com",
    )

    fun hostAllowed(host: String?): Boolean = host != null && host.lowercase() in HOSTS

    private val CORE = Regex("(\\d+(?:\\.\\d+)*)(.*)$", RegexOption.DOT_MATCHES_ALL)

    private fun isPre(rest: String) = Regex("^[-_.]?[A-Za-z]").containsMatchIn(rest.trim()) && !rest.trim().startsWith(".")

    fun compareNames(a: String, b: String): Int? {
        if (isBuildCounter(a) || isBuildCounter(b)) return null
        val ma = CORE.find(a.trim()) ?: return null
        val mb = CORE.find(b.trim()) ?: return null
        val pa = ma.groupValues[1].split('.').map { it.toLongOrNull() ?: 0L }
        val pb = mb.groupValues[1].split('.').map { it.toLongOrNull() ?: 0L }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = pa.getOrElse(i) { 0L }.compareTo(pb.getOrElse(i) { 0L })
            if (d != 0) return d
        }
        val prA = isPre(ma.groupValues[2])
        val prB = isPre(mb.groupValues[2])
        return if (prA == prB) 0 else if (prA) -1 else 1
    }

    private val BUILD_TAG = Regex("^build[-_ ]?\\d+$", RegexOption.IGNORE_CASE)
    fun isBuildCounter(name: String): Boolean = BUILD_TAG.matches(name.trim())

    fun pickApk(names: List<String>, wanted: String): String? {
        if (wanted in names) return wanted
        val apks = names.filter { it.endsWith(".apk", ignoreCase = true) }
        if (apks.size == 1) return apks[0]
        return apks.filter { it.contains("matchitool", ignoreCase = true) }.singleOrNull()
    }

    private val TAG_PAGE = Regex("^(https://github\\.com/[^/]+/[^/]+)/releases/tag/([^/?#]+)/?(?:[?#].*)?$", RegexOption.IGNORE_CASE)
    fun normalizeReleaseLink(link: String, asset: String = "MatchiTOOL.apk"): String {
        val m = TAG_PAGE.find(link.trim()) ?: return link.trim()
        return m.groupValues[1] + "/releases/download/" + m.groupValues[2] + "/" + asset
    }

    fun releaseFailure(code: Int, rateRemaining: String?): String =
        if ((code == 403 || code == 429) && (rateRemaining == "0" || code == 429))
            "GitHub rate limit reached (60 checks per hour without signing in). Try again later."
        else "Release check failed (HTTP $code)."
}
