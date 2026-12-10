package com.matchi.tool

import android.content.Context

object HookAsset {
    fun body(ctx: Context): String = ctx.assets.open("bin/hook.sh").bufferedReader().use { it.readText() }
    fun sha(ctx: Context): String = SambaHook.sha256(body(ctx))
    fun loopBody(ctx: Context): String = ctx.assets.open("bin/matchi_samba.sh").bufferedReader().use { it.readText() }
    fun loopSha(ctx: Context): String = SambaHook.sha256(loopBody(ctx))
}
