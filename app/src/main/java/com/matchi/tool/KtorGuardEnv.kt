package com.matchi.tool

import android.content.Context

internal class KtorGuardEnv(private val ctx: Context, override val login: LoginGuard = LoginGuard()) : GuardEnv {
    override val tlsActive: Boolean get() = Tls.active
    override fun isHotspotClient(ip: String): Boolean = HostControl.isHotspotClient(ctx, ip)
    override fun sessionValid(token: String?, touch: Boolean): Boolean = Sessions.validate(ctx, token, touch)
    override fun sessionAgeMs(token: String?): Long? = Sessions.ageMs(ctx, token)
    override fun rootOverHttp(): Boolean = Prefs.rootOverHttp(ctx)
    override fun csp(): String = NetPolicy.csp(Prefs.netHosts(ctx), Prefs.netStrict(ctx))
    override fun log(level: String, tag: String, msg: String) = LogCatcher.log(level, tag, msg)
    override fun unexpected(site: String, e: Throwable) = Quiet.note(site, e)
    override fun deliberate(e: Exception): Boolean = super.deliberate(e) || e is ApkUpdater.UpdateException
}
