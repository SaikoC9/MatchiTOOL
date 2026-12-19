package com.matchi.tool

// Written by scripts/gen_binary_hashes.py. Do not edit by hand.
object BinaryHashes {
    private val TABLE: Map<String, String> = mapOf(
        "curl" to "45fe3a3c778f0e783e16bac4568f6b385b25fa339e28e3f09d2f4d37b490d901",
        "jq" to "a8dc0221d8a6e7d67feb16882768585e6f339dcf0fce1e828761c2c4f1ca3050",
        "matchi-doctor" to "13886ff6f7fc02535bbb5e22a1826dad4258173dd3e5604cffad96669bc0193e",
        "matchi-guard" to "cea4aa8fdaa9fcf0288460b5b4c1ad70097277ced4f2d29efedc24e70468425f",
        "matchi-sampler" to "1b2bb7b42ab86ab91358d8aae61510307d1f2345ceb8cf7bb45c28f4814791f7",
        "sendat" to "ebea4bf5bfc22378508725d9b87d933ea09b8ce0ea8e24ebd4fce453178d5e82",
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
