package br.com.redesurftank.havalshisuku.managers

import br.com.redesurftank.havalshisuku.models.CarConstants
import org.json.JSONObject

/**
 * Estado dos 32 testemunhos desenhados pelo [br.com.redesurftank.havalshisuku.projectors.InstrumentProjector2].
 *
 * A maior parte vem de car.ipk_light.* (os mesmos sinais que o cluster do carro
 * usa) e de car.basic.* para luzes, portas, cinto, pneus e combustível. As
 * chaves usadas aqui precisam estar em ServiceManager.DEFAULT_KEYS para o
 * ControlService publicá-las.
 *
 * IDs 1..32 batem com app/src/main/res/raw/cluster_alerts.html.
 * Alguns testemunhos não têm sinal no HEV (limpador) ou compartilham um único
 * sinal (CC e ACC usam o CCO); ficam sem regra até termos a propriedade certa.
 */
object ClusterAlertsManager {
    private fun raw(key: String): String? =
        ServiceManager.getInstance().getData(key)?.trim()

    private fun isOn(key: String): Boolean {
        val value = raw(key) ?: return false
        if (value.isEmpty() || value == "-1" || value.equals("false", true) || value.equals("null", true)) {
            return false
        }
        val number = value.toFloatOrNull()
        if (number != null) return number > 0f
        if (value.equals("true", true) || value.equals("on", true)) return true
        // Alguns status vêm como lista/bitmask ("1,0,0,0"); qualquer dígito
        // diferente de zero acende o testemunho.
        val digits = value.filter { it.isDigit() }
        return digits.any { it != '0' }
    }

    private fun anyOn(vararg keys: String): Boolean = keys.any { isOn(it) }

    private fun fuelLow(): Boolean {
        if (isOn(CarConstants.CAR_IPK_LIGHT_FUEL_LOW.value)) return true
        val percentage = raw(CarConstants.CAR_BASIC_REMAIN_FUEL_PERCENTAGE.value)
            ?.toFloatOrNull()
        return percentage != null && percentage <= 15f
    }

    private fun lowVoltage(): Boolean {
        val voltage = raw(CarConstants.CAR_BASIC_BATTERY_VOLTAGE.value)
            ?.toFloatOrNull()
        return voltage != null && voltage > 0.1f && voltage < 11.5f
    }

    private val RULES: Map<Int, () -> Boolean> = linkedMapOf(
        1 to {
            anyOn(
                CarConstants.CAR_BASIC_LEFT_TURN_LIGHT_STATUS.value,
                CarConstants.CAR_BASIC_LEFT_TURN_INDICATOR_LIGHT_STATUS.value
            )
        },
        2 to { isOn(CarConstants.CAR_BASIC_HIGH_BEAM_LIGHT_STATUS.value) },
        3 to {
            anyOn(
                CarConstants.CAR_BASIC_LOW_BEAM_LIGHT_STATUS.value,
                CarConstants.CAR_BASIC_LOW_LIGHT_STATUS.value
            )
        },
        4 to { isOn(CarConstants.CAR_BASIC_FRONT_FOG_LIGHT_STATUS.value) },
        5 to { isOn(CarConstants.CAR_BASIC_REAR_FOG_LIGHT_STATUS.value) },
        6 to { isOn(CarConstants.CAR_IPK_LIGHT_CCO_INDICATOR.value) },
        7 to { isOn(CarConstants.CAR_IPK_LIGHT_LKA_INDICATOR.value) },
        8 to { isOn(CarConstants.CAR_IPK_LIGHT_LDW_INDICATOR.value) },
        9 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_FCW_INDICATOR.value,
                CarConstants.CAR_IPK_INFO_FCW_WARNING.value
            )
        },
        10 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_BSD_INDICATOR.value,
                CarConstants.CAR_IPK_INFO_BSD_LCA_WARNING_REQLEFT.value,
                CarConstants.CAR_IPK_INFO_BSD_LCA_WARNING_REQRIGHT.value
            )
        },
        11 to {
            anyOn(
                CarConstants.CAR_BASIC_FATIGUE_WARNING.value,
                CarConstants.CAR_DMS_FEEDBACK_FATIGUE_DRIVING_STATE.value,
                CarConstants.CAR_DMS_FEEDBACK_DISTRACTED_STATE.value
            )
        },
        12 to {
            anyOn(
                CarConstants.CAR_BASIC_RIGHT_TURN_LIGHT_STATUS.value,
                CarConstants.CAR_BASIC_RIGHT_TURN_INDICATOR_LIGHT_STATUS.value
            )
        },
        13 to { isOn(CarConstants.CAR_IPK_LIGHT_SOUND_PROMPT_SYSTEM.value) },
        14 to { isOn(CarConstants.CAR_IPK_LIGHT_VCU_READY_STATE.value) },
        15 to { isOn(CarConstants.CAR_IPK_LIGHT_ABS_INDICATOR.value) },
        16 to { isOn(CarConstants.CAR_IPK_LIGHT_ESP_INDICATOR.value) },
        17 to { isOn(CarConstants.CAR_IPK_LIGHT_AIRBAG.value) },
        18 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_SEAT_BELT_WARNING_INDICATOR.value,
                CarConstants.CAR_BASIC_SEAT_BELT_WARNING.value
            )
        },
        19 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_BATTERY_CHARGE_INDICATOR.value,
                CarConstants.CAR_IPK_LIGHT_CHARGE_SYSTEM_INDICATOR.value
            ) || lowVoltage()
        },
        20 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_ENGINE_OIL_LOW_PRESSURE_WARNING.value,
                CarConstants.CAR_BASIC_ENGINE_OIL_LOW_PRESSURE_WARNING.value,
                CarConstants.CAR_BASIC_OIL_LOW_WARNING.value
            )
        },
        21 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_ENGINE_MALFUNCTION.value,
                CarConstants.CAR_IPK_LIGHT_MOTOR_MALFUNCTION.value
            )
        },
        22 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_EPS_ALERT.value,
                CarConstants.CAR_IPK_LIGHT_EPS_OFF.value
            )
        },
        23 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_EPARK_INDICATOR.value,
                CarConstants.CAR_BASIC_EPB_STATE.value,
                CarConstants.CAR_BASIC_HAND_BRAKE_STATUS.value
            )
        },
        24 to { isOn(CarConstants.CAR_IPK_LIGHT_BRAKING_SYSTEM_INDICATOR.value) },
        25 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_TPMS_WARNING.value,
                CarConstants.CAR_BASIC_TIREPRESS_WARNING.value,
                CarConstants.CAR_BASIC_TPMS_WARNING.value
            )
        },
        26 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_DOOR_WARNING.value,
                CarConstants.CAR_BASIC_DOOR_STATUS.value
            )
        },
        27 to { fuelLow() },
        // 28 (fluido do limpador): o HEV não publica o nível; fica sem regra.
        29 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_ENGINE_WATER_TEMP_HIGH.value,
                CarConstants.CAR_BASIC_COOLANT_TEMP_WARNING.value
            )
        },
        30 to {
            anyOn(
                CarConstants.CAR_IPK_LIGHT_HYBRID_POWER_SYSTEM.value,
                CarConstants.CAR_IPK_LIGHT_POWER_BATTERY_ALARM_INDICATOR.value,
                CarConstants.CAR_IPK_LIGHT_POWER_BATTERY_LOW.value
            )
        },
        31 to { isOn(CarConstants.CAR_IPK_LIGHT_REDUCE_POWER_INDICATOR.value) },
        // 32 (cruzeiro não adaptativo): o CCO já alimenta o ACC (id 6).
        28 to { false },
        32 to { false }
    )

    val relevantKeys: Set<String> = linkedSetOf(
        CarConstants.CAR_BASIC_LEFT_TURN_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_RIGHT_TURN_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_LEFT_TURN_INDICATOR_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_RIGHT_TURN_INDICATOR_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_HIGH_BEAM_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_LOW_BEAM_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_LOW_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_FRONT_FOG_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_REAR_FOG_LIGHT_STATUS.value,
        CarConstants.CAR_BASIC_SEAT_BELT_WARNING.value,
        CarConstants.CAR_BASIC_TIREPRESS_WARNING.value,
        CarConstants.CAR_BASIC_TPMS_WARNING.value,
        CarConstants.CAR_BASIC_COOLANT_TEMP_WARNING.value,
        CarConstants.CAR_BASIC_ENGINE_OIL_LOW_PRESSURE_WARNING.value,
        CarConstants.CAR_BASIC_OIL_LOW_WARNING.value,
        CarConstants.CAR_BASIC_BATTERY_VOLTAGE.value,
        CarConstants.CAR_BASIC_HAND_BRAKE_STATUS.value,
        CarConstants.CAR_BASIC_EPB_STATE.value,
        CarConstants.CAR_BASIC_FATIGUE_WARNING.value,
        CarConstants.CAR_BASIC_DOOR_STATUS.value,
        CarConstants.CAR_BASIC_REMAIN_FUEL_PERCENTAGE.value,
        CarConstants.CAR_DMS_FEEDBACK_FATIGUE_DRIVING_STATE.value,
        CarConstants.CAR_DMS_FEEDBACK_DISTRACTED_STATE.value,
        CarConstants.CAR_IPK_LIGHT_ABS_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_AIRBAG.value,
        CarConstants.CAR_IPK_LIGHT_BATTERY_CHARGE_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_CHARGE_SYSTEM_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_BRAKING_SYSTEM_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_BSD_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_CCO_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_DOOR_WARNING.value,
        CarConstants.CAR_IPK_LIGHT_ENGINE_MALFUNCTION.value,
        CarConstants.CAR_IPK_LIGHT_ENGINE_OIL_LOW_PRESSURE_WARNING.value,
        CarConstants.CAR_IPK_LIGHT_ENGINE_WATER_TEMP_HIGH.value,
        CarConstants.CAR_IPK_LIGHT_EPARK_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_EPS_ALERT.value,
        CarConstants.CAR_IPK_LIGHT_EPS_OFF.value,
        CarConstants.CAR_IPK_LIGHT_ESP_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_FCW_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_FUEL_LOW.value,
        CarConstants.CAR_IPK_LIGHT_HYBRID_POWER_SYSTEM.value,
        CarConstants.CAR_IPK_LIGHT_LDW_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_LKA_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_MOTOR_MALFUNCTION.value,
        CarConstants.CAR_IPK_LIGHT_POWER_BATTERY_ALARM_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_POWER_BATTERY_LOW.value,
        CarConstants.CAR_IPK_LIGHT_REDUCE_POWER_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_SEAT_BELT_WARNING_INDICATOR.value,
        CarConstants.CAR_IPK_LIGHT_SOUND_PROMPT_SYSTEM.value,
        CarConstants.CAR_IPK_LIGHT_TPMS_WARNING.value,
        CarConstants.CAR_IPK_LIGHT_VCU_READY_STATE.value,
        CarConstants.CAR_IPK_INFO_FCW_WARNING.value,
        CarConstants.CAR_IPK_INFO_BSD_LCA_WARNING_REQLEFT.value,
        CarConstants.CAR_IPK_INFO_BSD_LCA_WARNING_REQRIGHT.value
    )

    /** JSON no formato {"1":true,...} para o window.setAlerts do WebView. */
    fun stateJson(): String {
        val json = JSONObject()
        RULES.forEach { (id, rule) ->
            json.put(id.toString(), rule())
        }
        return json.toString()
    }
}
