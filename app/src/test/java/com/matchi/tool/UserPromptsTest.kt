package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Test

class UserPromptsTest {
    @Test fun batteryNoAskWhenExemptOrNotNeeded() {
        assertEquals(BatteryAsk.Step.NONE, BatteryAsk.step(true, true, 0, true, true))
        assertEquals(BatteryAsk.Step.NONE, BatteryAsk.step(false, false, 0, true, true))
    }

    @Test fun batteryAsksTwiceAtMost() {
        assertEquals(BatteryAsk.Step.REQUEST, BatteryAsk.step(false, true, 0, true, true))
        assertEquals(BatteryAsk.Step.REQUEST, BatteryAsk.step(false, true, 1, true, true))
        assertEquals(BatteryAsk.Step.NONE, BatteryAsk.step(false, true, 2, true, true))
    }

    @Test fun batteryFallsBackToTheSettingsList() {
        assertEquals(BatteryAsk.Step.SETTINGS, BatteryAsk.step(false, true, 0, false, true))
        assertEquals(BatteryAsk.Step.NONE, BatteryAsk.step(false, true, 0, false, false))
    }

    @Test fun installKeepsRootWhenRootWorks() {
        assertEquals(InstallRoute.Route.ROOT, InstallRoute.pick(false, true, false))
    }

    @Test fun installWithoutRoot() {
        assertEquals(InstallRoute.Route.SESSION, InstallRoute.pick(true, false, true))
        assertEquals(InstallRoute.Route.ALLOW_UNKNOWN, InstallRoute.pick(true, false, false))
        assertEquals(InstallRoute.Route.ROLLBACK_NEEDS_ROOT, InstallRoute.pick(true, true, true))
    }

    @Test fun installUsesAdbWhenItIsReady() {
        assertEquals(InstallRoute.Route.ADB, InstallRoute.pick(true, false, false, true))
        assertEquals(InstallRoute.Route.ADB, InstallRoute.pick(true, false, true, true))
        assertEquals(InstallRoute.Route.ROOT, InstallRoute.pick(false, false, false, true))
        assertEquals(InstallRoute.Route.ROLLBACK_NEEDS_ROOT, InstallRoute.pick(true, true, true, true))
        assertEquals(InstallRoute.Route.ALLOW_UNKNOWN, InstallRoute.pick(true, false, false, false))
    }

    @Test fun unknownSourcesAskedOnlyWithoutRootAndNotGranted() {
        assertEquals(true, UnknownSourcesAsk.due(true, false, 0, true))
        assertEquals(true, UnknownSourcesAsk.due(true, false, 1, true))
        assertEquals(false, UnknownSourcesAsk.due(true, false, 2, true))
        assertEquals(false, UnknownSourcesAsk.due(false, false, 0, true))
        assertEquals(false, UnknownSourcesAsk.due(true, true, 0, true))
        assertEquals(false, UnknownSourcesAsk.due(true, false, 0, false))
    }

    @Test fun adbWarmupStopsOnceAuthorizedOrTriedEnough() {
        assertEquals(true, AdbWarmup.due(true, false, 0))
        assertEquals(true, AdbWarmup.due(true, false, 2))
        assertEquals(false, AdbWarmup.due(true, false, 3))
        assertEquals(false, AdbWarmup.due(true, true, 0))
        assertEquals(false, AdbWarmup.due(false, false, 0))
    }

    @Test fun statusText() {
        assertEquals("Installed", InstallStatus.text(0, "ignored"))
        assertEquals("Waiting for your confirm tap on the F50 screen", InstallStatus.text(-1, null))
        assertEquals("Not enough storage: no space", InstallStatus.text(6, " no space "))
        assertEquals("Install failed", InstallStatus.text(1, ""))
    }
}
