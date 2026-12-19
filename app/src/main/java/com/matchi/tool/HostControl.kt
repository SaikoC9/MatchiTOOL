package com.matchi.tool

import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket

object HostControl {

    private val hotspotIf = Regex("^(br|ap|swlan|usb|rndis|ecm)[0-9a-z_-]*$")
    private class Net(val addr: Int, val mask: Int)
    @Volatile private var cachedNets: List<Net> = emptyList()
    @Volatile private var cachedV6Nets: List<Pair<ByteArray, Int>> = emptyList()
    @Volatile private var cachedAt = 0L

    private fun v4(s: String): Int? {
        val o = s.split(".").mapNotNull { it.toIntOrNull() }
        if (o.size != 4 || o.any { it !in 0..255 }) return null
        return (o[0] shl 24) or (o[1] shl 16) or (o[2] shl 8) or o[3]
    }

    @Suppress("DEPRECATION")
    private fun upstreamInterfaces(ctx: Context): Set<String> = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.allNetworks.mapNotNull { n -> cm.getLinkProperties(n) }
            .filter { lp -> lp.routes.any { it.isDefaultRoute } }
            .mapNotNull { it.interfaceName?.lowercase() }.toSet()
    } catch (e: Exception) { Quiet.note("HostControl.upstreamInterfaces", e); emptySet() }

    private fun hotspotNets(ctx: Context): List<Net> {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 5_000) return cachedNets
        val out = ArrayList<Net>()
        val out6 = ArrayList<Pair<ByteArray, Int>>()
        val upstream = upstreamInterfaces(ctx)
        try {
            for (nif in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces() ?: return cachedNets)) {
                if (!nif.isUp || nif.isLoopback || !hotspotIf.matches(nif.name.lowercase()) || nif.name.lowercase() in upstream) continue
                for (ia in nif.interfaceAddresses) {
                    val prefix = ia.networkPrefixLength.toInt()
                    val a = ia.address
                    if (a is java.net.Inet4Address) {
                        if (!a.isSiteLocalAddress || prefix < 8 || prefix > 30) continue
                        val mask = (-1) shl (32 - prefix)
                        out.add(Net(v4(a.hostAddress ?: continue) ?: continue, mask))
                    } else if (a is java.net.Inet6Address && !a.isLinkLocalAddress && !a.isMulticastAddress && prefix in 1..128) {
                        out6.add(a.address to prefix)
                    }
                }
            }
        } catch (e: Exception) { Quiet.note("HostControl.hotspotNets", e) }
        cachedNets = out
        cachedV6Nets = out6
        cachedAt = now
        return out
    }

    fun isHotspotClient(ctx: Context, raw: String): Boolean {
        var ip = raw.substringBefore('%').lowercase()
        if (ip.startsWith("::ffff:")) ip = ip.removePrefix("::ffff:")
        if (ip == "::1" || ip == "0:0:0:0:0:0:0:1" || ip == "localhost") return true
        if (ip.contains(':')) {
            hotspotNets(ctx) // refresh both address-family caches
            val address = try { java.net.InetAddress.getByName(ip) as? java.net.Inet6Address } catch (_: Exception) { null } ?: return false
            val bytes = address.address
            return cachedV6Nets.any { (network, prefix) ->
                val full = prefix / 8
                val rem = prefix % 8
                var matches = true
                for (i in 0 until full) if (bytes[i] != network[i]) { matches = false; break }
                if (matches && rem > 0) {
                    val mask = (0xff shl (8 - rem)) and 0xff
                    matches = (bytes[full].toInt() and mask) == (network[full].toInt() and mask)
                }
                matches
            }
        }
        val v = v4(ip) ?: return false
        if ((v ushr 24) == 127) return true
        return hotspotNets(ctx).any { (v and it.mask) == (it.addr and it.mask) }
    }

    fun webAddress(ctx: Context): String {
        val ip = try {
            val found = ArrayList<Pair<Int, String>>()
            val upstream = upstreamInterfaces(ctx)
            for (nif in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces() ?: return "${Prefs.zteHost(ctx)}:${Prefs.PORT}")) {
                if (!nif.isUp || nif.isLoopback) continue
                val n = nif.name.lowercase()
                if (!hotspotIf.matches(n) || n in upstream) continue
                val rank = if (n.startsWith("br") || n.startsWith("ap") || n.startsWith("swlan")) 0 else 2
                for (a in java.util.Collections.list(nif.inetAddresses)) {
                    if (a is java.net.Inet4Address && a.isSiteLocalAddress) found.add(rank to (a.hostAddress ?: continue))
                }
            }
            found.minByOrNull { it.first }?.second
        } catch (e: Exception) { Quiet.note("HostControl.webAddress", e); null }
        return "${ip ?: Prefs.zteHost(ctx)}:${Prefs.PORT}"
    }

    fun lanInterfaceNames(): String {
        return try {
            val all = java.net.NetworkInterface.getNetworkInterfaces() ?: return ""
            java.util.Collections.list(all)
                .filter { it.isUp && !it.isLoopback && hotspotIf.matches(it.name.lowercase()) }
                .map { it.name.lowercase() }.sorted().joinToString(",")
        } catch (e: Exception) { Quiet.note("HostControl.lanInterfaceNames", e); "" }
    }

    fun openLanFirewall(ctx: Context) {
        RootShell.run(ctx, lanFirewallScript(Prefs.PORT), 15_000)
    }

    internal fun lanFirewallScript(port: Int): String = """
        UP=" §( { ip route show default 2>/dev/null; ip route show table all 2>/dev/null | grep '^default'; ip route get 8.8.8.8 2>/dev/null; } | sed -n 's/.* dev \([^ ]*\).*/\1/p' | sort -u | tr '\n' ' ')"
        for t in iptables ip6tables; do
          command -v §t >/dev/null 2>&1 || continue
          for path in /sys/class/net/*; do
            [ -e "§path" ] || continue
            i=§{path##*/}
            case "§i" in
              br*|ap*|swlan*|usb*|rndis*|ecm*)
                case "§UP" in *" §i "*) continue;; esac
                §t -C INPUT -i "§i" -p tcp --dport $port -j ACCEPT 2>/dev/null || §t -I INPUT 1 -i "§i" -p tcp --dport $port -j ACCEPT 2>/dev/null
                ;;
            esac
          done
        done
        echo done
    """.trimIndent().replace('§', '$')

    fun closeLanFirewall(ctx: Context) {
        RootShell.run(ctx, lanFirewallCloseScript(Prefs.PORT), 4_000)
    }

    internal fun lanFirewallCloseScript(port: Int): String = """
        for t in iptables ip6tables; do
          command -v §t >/dev/null 2>&1 || continue
          for path in /sys/class/net/*; do
            [ -e "§path" ] || continue
            i=§{path##*/}
            case "§i" in
              br*|ap*|swlan*|usb*|rndis*|ecm*)
                n=0
                while [ §n -lt 5 ] && §t -D INPUT -i "§i" -p tcp --dport $port -j ACCEPT 2>/dev/null; do n=§((n+1)); done
                ;;
            esac
          done
        done
        echo done
    """.trimIndent().replace('§', '$')

    fun isHostUp(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", Prefs.PORT), 500) }
        true
    } catch (_: Exception) { false }
}
