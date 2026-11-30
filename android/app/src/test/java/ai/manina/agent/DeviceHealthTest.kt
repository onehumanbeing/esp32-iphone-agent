package ai.manina.agent

import ai.manina.agent.service.DeviceHealth
import ai.manina.agent.service.DeviceHealth.Tip
import ai.manina.agent.service.Health
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHealthTest {
    @Test fun batteryOnlyWhenUnplugged() {
        assertTrue(DeviceHealth.shouldWarn(Health(battery = 0.25f, plugged = false)))
        assertFalse(DeviceHealth.shouldWarn(Health(battery = 0.25f, plugged = true)))
        assertFalse(DeviceHealth.shouldWarn(Health(battery = -1f, plugged = false))) // unknown
        assertTrue(DeviceHealth.shouldPause(Health(battery = 0.05f, plugged = false)))
        assertFalse(DeviceHealth.shouldPause(Health(battery = 0.15f, plugged = false)))
    }

    @Test fun tipsOnceEach() {
        val bad = Health(battery = 0.2f, plugged = false, saver = true, thermal = 3, freeBytes = 100L * 1024 * 1024)
        assertEquals(listOf(Tip.Battery, Tip.Saver, Tip.Hot, Tip.Storage), DeviceHealth.tips(bad, emptySet()))
        assertEquals(listOf(Tip.Storage), DeviceHealth.tips(bad, setOf(Tip.Battery, Tip.Saver, Tip.Hot)))
        assertEquals(emptyList<Tip>(), DeviceHealth.tips(Health(battery = 0.9f, thermal = 2, freeBytes = 8L shl 30), emptySet()))
        assertEquals(emptyList<Tip>(), DeviceHealth.tips(Health(freeBytes = -1), emptySet())) // storage unknown: no tip
    }
}
