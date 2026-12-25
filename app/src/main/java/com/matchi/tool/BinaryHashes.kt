package com.matchi.tool

// Written by scripts/gen_binary_hashes.py. Do not edit by hand.
object BinaryHashes {
    private val TABLE: Map<String, String> = mapOf(
        "curl" to "5bba13e590477ad986307228f23ce5d9df3d1d47e1f163d3d51b6dfab3ed398b",
        "jq" to "a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050",
        "matchi-doctor" to "751858339a6674e5be39e43e21e4adc9049d67f16b59ef4131609f877c7fafab",
        "matchi-guard" to "8749ef62b97be0b5e15c38c09b801bd965aff7038efefb14887e145bc571fc36",
        "matchi-sampler" to "253c9fb4638ea15eedc3a0f24103969488d4d895d402dd7009c21bd4939c11e0",
        "skat" to "7b32ee3824783868d791775e52760b7f6cfd11bf425539519c14a82826e58c88",
        "sha256" to "c937b0f3728d3ade2212d2de2e3ec258b396e5efc26821c4816528f484a868eb",
        "zreq" to "8758fdcb28e4ef16786ad2c9082b556a5cfe2ecdb201526ac741ef176f7641b0",
        "iperf3" to "4083aaf33932ad3fe353f74bbe575fb7e803feefe87428cb68f8ec3e91d08b4b",
    )

    /** The name of every bundled executable that is copied to the app's files folder. */
    fun names(): List<String> = TABLE.keys.toList()

    /** The SHA-256 (lowercase hex) the build was made with, or null for a name that is not bundled. */
    fun expected(name: String): String? = TABLE[name]

    internal fun table(): Map<String, String> = TABLE
}
