package com.matchi.tool

object CurlCa {
    const val PEM = "/data/local/matchitool/bin/cacert.pem"
    val DIRS = listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts")

    fun prelude(pem: String = PEM, dirs: List<String> = DIRS): String {
        require(pem.none { it == '\'' || it == '\n' } && dirs.none { d -> d.any { it == '\'' || it == '\n' || it == ' ' } }) { "unsafe path" }
        val s = "if [ -z \"§CURL_CA_BUNDLE\" ] && [ -z \"§SSL_CERT_FILE\" ]; then\n" +
            "  CA_B='$pem'; CA_D=\n" +
            "  for CA_X in ${dirs.joinToString(" ") { "'$it'" }}; do [ -d \"§CA_X\" ] && { CA_D=§CA_X; break; }; done\n" +
            "  if [ -n \"§CA_D\" ]; then\n" +
            "    if [ ! -s \"§CA_B\" ] || [ \"§CA_D\" -nt \"§CA_B\" ]; then\n" +
            "      mkdir -p \"§{CA_B%/*}\" 2>/dev/null\n" +
            "      cat \"§CA_D\"/* > \"§CA_B.§§\" 2>/dev/null && [ -s \"§CA_B.§§\" ] && chmod 644 \"§CA_B.§§\" && mv -f \"§CA_B.§§\" \"§CA_B\" || rm -f \"§CA_B.§§\"\n" +
            "    fi\n" +
            "    [ -s \"§CA_B\" ] && export CURL_CA_BUNDLE=\"§CA_B\"\n" +
            "  fi\n" +
            "  unset CA_B CA_D CA_X\n" +
            "fi\n"
        return s.replace('§', '$')
    }
}
