package com.matchi.tool

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

internal object MediumProbe {
    private const val CHANNEL = NotifyChannel.ID
    private const val CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL"

    private fun section(block: () -> JSONObject): JSONObject =
        try { block() } catch (e: Exception) { JSONObject().put("error", "${e.javaClass.simpleName}: ${e.message}".take(160)) }

    private fun JSONObject.putSafe(key: String, block: () -> Any?): JSONObject =
        try { put(key, block() ?: JSONObject.NULL) } catch (e: Exception) { put(key, "error: ${e.javaClass.simpleName}: ${e.message}".take(120)) }

    private fun declared(ctx: Context, permission: String): Boolean {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        return info.requestedPermissions?.contains(permission) == true
    }

    private fun resolves(ctx: Context, intent: Intent): String =
        ctx.packageManager.resolveActivity(intent, 0)?.activityInfo?.let { "${it.packageName}/${it.name}" } ?: ""

    fun report(ctx: Context): JSONObject {
        val pkg = ctx.packageName
        val out = JSONObject()
            .put("sdk", Build.VERSION.SDK_INT)
            .put("targetSdk", ctx.applicationInfo.targetSdkVersion)

        out.put("notification", section {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val o = JSONObject().put("enabled", nm.areNotificationsEnabled())
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = nm.getNotificationChannel(CHANNEL)
                o.put("channelExists", ch != null)
                if (ch != null) o.put("channelImportance", ch.importance).put("channelImportanceMinIs", NotificationManager.IMPORTANCE_MIN)
                val t = "matchi_probe"
                nm.createNotificationChannel(NotificationChannel(t, "probe", NotificationManager.IMPORTANCE_MIN))
                o.put("freshMinChannelImportance", nm.getNotificationChannel(t)?.importance ?: -1)
                nm.deleteNotificationChannel(t)
            }
            o
        })

        out.put("battery", section {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            JSONObject()
                .putSafe("ignoring") { pm.isIgnoringBatteryOptimizations(pkg) }
                .putSafe("permissionDeclared") { declared(ctx, "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") }
                .putSafe("requestHandler") { resolves(ctx, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg"))) }
                .putSafe("settingsHandler") { resolves(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        })

        out.put("install", section {
            val pm = ctx.packageManager
            JSONObject()
                .putSafe("permissionDeclared") { declared(ctx, "android.permission.REQUEST_INSTALL_PACKAGES") }
                .putSafe("canRequestPackageInstalls") { if (Build.VERSION.SDK_INT >= 26) pm.canRequestPackageInstalls() else null }
                .putSafe("installerOfThisApp") { pm.getInstallerPackageName(pkg) ?: "" }
                .putSafe("confirmHandler") { resolves(ctx, Intent(CONFIRM_INSTALL)) }
                .putSafe("installPackageHandler") { resolves(ctx, Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(Uri.parse("content://$pkg/probe.apk"), "application/vnd.android.package-archive")) }
                .putSafe("unknownSourcesSettings") { if (Build.VERSION.SDK_INT >= 26) resolves(ctx, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg"))) else "" }
                .putSafe("openSessions") { pm.packageInstaller.mySessions.size }
                .putSafe("installerPackages") { JSONArray().also { a -> for (p in pm.getInstalledPackages(0)) if (p.packageName.contains("packageinstaller", true)) a.put(p.packageName) } }
        })
        return out
    }
}

internal fun WebServer.routeProbe(s: Req, uri: String): Reply? = when {
    uri == "/api/usermode/medium" && s.method == Method.GET -> json(St.OK, MediumProbe.report(ctx))
    else -> null
}
