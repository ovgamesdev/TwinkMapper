package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Повтор настроек, которые лента не приняла (потерянный UDP-пакет). */
class ConfigSyncTest {

    private val base = DeviceConfig(
        ledCount = 100, power = true, bright = 200, autoSwitch = false, random = false,
        periodMin = 3, offTimer = false, offMinutes = 30, currentEffect = 4,
    )

    @Test fun appliedSettingsNeedNothing() {
        val local = base.copy(autoSwitch = true)
        assertTrue(ConfigSync.fixes(local, local, setOf("auto")).isEmpty())
    }

    @Test fun lostAutoSwitchIsResent() {
        val local = base.copy(autoSwitch = false)
        val remote = base.copy(autoSwitch = true)   // пакет «выключить» не дошёл
        val fixes = ConfigSync.fixes(local, remote, setOf("auto"))
        assertEquals(setOf("auto"), fixes.keys)
        assertArrayEquals(GtProtocol.setAutoSwitch(false), fixes["auto"])
    }

    @Test fun onlySentKeysAreChecked() {
        // питание на ленте поменяли кнопкой или расписанием: приложение его не отправляло и не трогает
        val local = base.copy(autoSwitch = true, power = true)
        val remote = base.copy(autoSwitch = true, power = false)
        assertTrue(ConfigSync.fixes(local, remote, setOf("auto")).isEmpty())
    }

    @Test fun currentEffectAndLedCountAreIgnored() {
        val remote = base.copy(currentEffect = 9, ledCount = 50)
        assertTrue(ConfigSync.fixes(base, remote, ConfigSync.KEYS).isEmpty())
    }

    @Test fun severalKeys() {
        val local = base.copy(periodMin = 7, random = true, offTimer = true, offMinutes = 90)
        val fixes = ConfigSync.fixes(local, base, ConfigSync.KEYS)
        assertEquals(setOf("prd", "rnd", "offT", "offS"), fixes.keys)
        assertArrayEquals(GtProtocol.setSwitchPeriod(7), fixes["prd"])
        assertArrayEquals(GtProtocol.setOffTimerMinutes(90), fixes["offS"])
    }
}
