package com.matchi.tool

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

object InstallPending {
    private const val TTL_MS = 5 * 60 * 1000L
    @Volatile var confirm: Intent? = null
    @Volatile var at = 0L
    @Volatile var wantUnknown = false
    @Volatile var message = ""

    fun takeConfirm(): Intent? {
        val i = confirm ?: return null
        confirm = null
        return if (System.currentTimeMillis() - at < TTL_MS) i else null
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        InstallPending.message = InstallStatus.text(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        LogCatcher.log("INFO", "InstallReceiver", InstallPending.message)
        if (status != InstallStatus.PENDING_USER_ACTION) return
        @Suppress("DEPRECATION")
        val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
        if (confirm == null) return
        InstallPending.confirm = confirm
        InstallPending.at = System.currentTimeMillis()
        try { context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Quiet.note("InstallReceiver.confirm", e) }
    }
}
