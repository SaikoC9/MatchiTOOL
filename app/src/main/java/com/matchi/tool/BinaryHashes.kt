package com.matchi.tool

// Written by scripts/gen_binary_hashes.py. Do not edit by hand.
object BinaryHashes {
    private val TABLE: Map<String, String> = mapOf(
        "curl" to "45fe3a3c778f0e783e16bac4568f6b385b25fa339e28e3f09d2f4d37b490d901",
        "jq" to "a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050",
        "matchi-doctor" to "2fae44e4086c6aad2233c2d74e4365377139602dce130e4eebd0a22e10e1f6d5",
        "matchi-guard" to "59af3e7da88fb5f70a7e36ce42555ef4f6f3cde0ae1bb12742e609805881944a",
        "matchi-sampler" to "253c9fb4638ea15eedc3a0f24103969488d4d895d402dd7009c21bd4939c11e0",
        "sendat" to "417f31fb348d0a9c905bd0dee78f0b10af7caa12ebcad84f6d86851cab4b4f9d",
        "sha256" to "c937b0f3728d3ade2212d2de2e3ec258b396e5efc26821c4816528f484a868eb",
        "zreq" to "98e655ad4fe996ca75570026fec0a72dadca692b7f8fdfeb65d09018fb355b18",
        "iperf3" to "4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b",
    )

    /** The name of every bundled executable that is copied to the app's files folder. */
    fun names(): List<String> = TABLE.keys.toList()

    /** The SHA-256 (lowercase hex) the build was made with, or null for a name that is not bundled. */
    fun expected(name: String): String? = TABLE[name]

    internal fun table(): Map<String, String> = TABLE
}
