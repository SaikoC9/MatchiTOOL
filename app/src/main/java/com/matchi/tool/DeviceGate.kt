package com.matchi.tool

import android.os.Build

object DeviceGate {
    val supported: Boolean by lazy { DeviceRule.isSupported(Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.DEVICE, Build.PRODUCT) }

    fun describe(): String =
        "manufacturer: ${Build.MANUFACTURER}\nbrand: ${Build.BRAND}\nmodel: ${Build.MODEL}\ndevice: ${Build.DEVICE}\nproduct: ${Build.PRODUCT}"
}
