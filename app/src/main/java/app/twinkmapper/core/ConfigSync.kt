package app.twinkmapper.core

/**
 * Проверка, что настройки, которые приложение только что отправило, действительно применились на ленте.
 * UDP не гарантирует доставку, а лента отбрасывает пакеты чаще раза в 50 мс: без проверки переключатель
 * в приложении может показывать одно, а лента делать другое (например, автосмена «выключена», но работает).
 */
object ConfigSync {
    /** Ключи очереди команд настроек, значение которых сверяется с лентой. */
    val KEYS: Set<String> = setOf("power", "bri", "auto", "rnd", "prd", "offT", "offS")

    /**
     * Команды, которые нужно отправить заново: для каждого ключа из [keys], чьё значение на ленте ([remote])
     * отличается от того, что показывает приложение ([local]). Остальные настройки не трогаются:
     * кнопка на ленте или расписание могли изменить их законно.
     */
    fun fixes(local: DeviceConfig, remote: DeviceConfig, keys: Set<String>): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        fun check(key: String, same: Boolean, packet: () -> ByteArray) {
            if (key in keys && !same) out[key] = packet()
        }
        check("power", local.power == remote.power) { GtProtocol.setPower(local.power) }
        check("bri", local.bright == remote.bright) { GtProtocol.setBrightness(local.bright) }
        check("prd", local.periodMin == remote.periodMin) { GtProtocol.setSwitchPeriod(local.periodMin) }
        check("rnd", local.random == remote.random) { GtProtocol.setRandomSwitch(local.random) }
        check("auto", local.autoSwitch == remote.autoSwitch) { GtProtocol.setAutoSwitch(local.autoSwitch) }
        check("offS", local.offMinutes == remote.offMinutes) { GtProtocol.setOffTimerMinutes(local.offMinutes) }
        check("offT", local.offTimer == remote.offTimer) { GtProtocol.setOffTimerEnabled(local.offTimer) }
        return out
    }
}
