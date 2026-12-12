package com.matchi.tool

object ScrcpyServer {
    const val VERSION = "5.0.1"
    const val ASSET = "bin/scrcpy-server"
    const val SHA256 = "764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536"

    const val REMOTE_JAR = "/data/local/tmp/scrcpy-server.jar"
    const val REMOTE_PID = "/data/local/tmp/scrcpy-server.pid"
    const val REMOTE_LOG = "/data/local/tmp/scrcpy-server.log"

    fun scid(n: Int): String = "%08x".format(n and 0x7fffffff)

    fun socket(scid: String): String = "localabstract:scrcpy_$scid"

    fun options(scid: String, bitrate: Int, maxFps: Int, maxSize: Int): String = listOf(
        "scid=$scid",
        "tunnel_forward=true",
        "audio=false",
        "control=false",
        "video_bit_rate=${bitrate.coerceIn(500_000, 8_000_000)}",
        "max_fps=${maxFps.coerceIn(5, 60)}",
        "max_size=${maxSize.coerceIn(240, 1920)}",
        "send_frame_meta=true",
        "cleanup=true",
        "video_codec_options=i-frame-interval=1",
    ).joinToString(" ")

    fun startCommand(scid: String, bitrate: Int, maxFps: Int, maxSize: Int): String =
        "rm -f $REMOTE_LOG; nohup sh -c 'echo \$\$ > $REMOTE_PID; export CLASSPATH=$REMOTE_JAR; " +
            "exec app_process / com.genymobile.scrcpy.Server $VERSION ${options(scid, bitrate, maxFps, maxSize)}' " +
            "> $REMOTE_LOG 2>&1 &"

    fun stopCommand(): String =
        "[ -f $REMOTE_PID ] && kill \$(cat $REMOTE_PID) 2>/dev/null; rm -f $REMOTE_PID; true"

    fun readyCommand(scid: String): String = "grep -q scrcpy_$scid /proc/net/unix"

    fun logCommand(): String = "tail -n 5 $REMOTE_LOG 2>/dev/null"

    fun remoteHashCommand(): String = "sha256sum $REMOTE_JAR 2>/dev/null"

    fun firstToken(text: String): String = text.trim().substringBefore(' ').lowercase()
}
