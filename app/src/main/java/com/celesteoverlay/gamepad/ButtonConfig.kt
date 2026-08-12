package com.celesteoverlay.gamepad

import org.json.JSONArray
import org.json.JSONObject

/**
 * Действие геймпада: человекочитаемая подпись на экране + код клавиши/оси Linux input,
 * который отправляется через uinput. Это ровно те коды, которые сообщает настоящий
 * физический геймпад, поэтому Android (и, соответственно, Celeste) распознаёт их
 * без какой-либо специальной настройки под наше виртуальное устройство.
 */
enum class GamepadAction(val actionId: String, val uinputCode: String, val defaultLabel: String) {
    A("A", "BTN_A", "A"),
    B("B", "BTN_B", "B"),
    X("X", "BTN_X", "X"),
    Y("Y", "BTN_Y", "Y"),
    LB("LB", "BTN_TL", "LB"),
    RB("RB", "BTN_TR", "RB"),
    LT("LT", "BTN_TL2", "LT"),
    RT("RT", "BTN_TR2", "RT"),
    START("START", "BTN_START", "Start"),
    SELECT("SELECT", "BTN_SELECT", "Select"),
    L3("L3", "BTN_THUMBL", "L3");

    companion object {
        fun fromId(id: String): GamepadAction? = values().firstOrNull { it.actionId == id }
    }
}

/**
 * Конфигурация одной круглой кнопки оверлея.
 * xFraction/yFraction — центр кнопки в долях ширины/высоты экрана (0..1),
 * это позволяет раскладке одинаково выглядеть на разных разрешениях/ориентациях.
 */
data class ButtonConfig(
    val action: GamepadAction,
    var label: String,
    var xFraction: Float,
    var yFraction: Float,
    var radiusDp: Float,
    var alpha: Float,
    var visible: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("action", action.actionId)
        put("label", label)
        put("x", xFraction)
        put("y", yFraction)
        put("radius", radiusDp)
        put("alpha", alpha)
        put("visible", visible)
    }

    companion object {
        fun fromJson(json: JSONObject): ButtonConfig? {
            val action = GamepadAction.fromId(json.optString("action")) ?: return null
            return ButtonConfig(
                action = action,
                label = json.optString("label", action.defaultLabel),
                xFraction = json.optDouble("x", 0.5).toFloat(),
                yFraction = json.optDouble("y", 0.5).toFloat(),
                radiusDp = json.optDouble("radius", 34.0).toFloat(),
                alpha = json.optDouble("alpha", 0.85).toFloat(),
                visible = json.optBoolean("visible", true)
            )
        }
    }
}

/** Конфигурация 8-позиционного джойстика (движение персонажа). */
data class JoystickConfig(
    var xFraction: Float,
    var yFraction: Float,
    var radiusDp: Float,
    var alpha: Float,
    var visible: Boolean = true,
    var deadzoneRatio: Float = 0.30f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("x", xFraction)
        put("y", yFraction)
        put("radius", radiusDp)
        put("alpha", alpha)
        put("visible", visible)
        put("deadzone", deadzoneRatio)
    }

    companion object {
        fun fromJson(json: JSONObject): JoystickConfig = JoystickConfig(
            xFraction = json.optDouble("x", 0.16).toFloat(),
            yFraction = json.optDouble("y", 0.70).toFloat(),
            radiusDp = json.optDouble("radius", 65.0).toFloat(),
            alpha = json.optDouble("alpha", 0.75).toFloat(),
            visible = json.optBoolean("visible", true),
            deadzoneRatio = json.optDouble("deadzone", 0.30).toFloat()
        )
    }
}

/**
 * Раскладка по умолчанию, подобранная под привязки в settings.celeste:
 *  - Left/Right/Up/Down  -> LeftThumbstick* / DPad*   -> джойстик
 *  - Jump / Confirm       -> A                          -> кнопка A (видна)
 *  - Dash                 -> X                          -> кнопка X (видна)
 *  - Talk / Cancel        -> B                          -> кнопка B (видна)
 *  - Grab                 -> RightShoulder / RightTrigger -> RB (видна) + RT (скрыта, опционально)
 *  - Pause                -> Start                       -> кнопка Start (видна)
 *  - Journal               -> LeftTrigger                 -> LT (скрыта, опционально)
 *  Y, LB, Select, L3 в settings.celeste не используются — добавлены выключенными
 *  на случай модов/будущих версий, их можно включить в настройках приложения.
 */
object DefaultLayout {

    fun buttons(): MutableList<ButtonConfig> = mutableListOf(
        ButtonConfig(GamepadAction.A, "A\nПрыжок", 0.865f, 0.82f, 36f, 0.85f, true),
        ButtonConfig(GamepadAction.B, "B\nДиалог", 0.945f, 0.70f, 34f, 0.85f, true),
        ButtonConfig(GamepadAction.X, "X\nРывок", 0.785f, 0.70f, 34f, 0.85f, true),
        ButtonConfig(GamepadAction.Y, "Y", 0.865f, 0.58f, 30f, 0.85f, false),
        ButtonConfig(GamepadAction.RB, "RB\nХват", 0.90f, 0.46f, 30f, 0.85f, true),
        ButtonConfig(GamepadAction.RT, "RT\nХват", 0.90f, 0.32f, 28f, 0.85f, false),
        ButtonConfig(GamepadAction.LB, "LB", 0.10f, 0.32f, 28f, 0.85f, false),
        ButtonConfig(GamepadAction.LT, "LT\nЖурнал", 0.10f, 0.46f, 28f, 0.85f, false),
        ButtonConfig(GamepadAction.START, "Start\nПауза", 0.92f, 0.06f, 22f, 0.75f, true),
        ButtonConfig(GamepadAction.SELECT, "Select", 0.08f, 0.06f, 22f, 0.75f, false),
        ButtonConfig(GamepadAction.L3, "L3", 0.16f, 0.55f, 20f, 0.75f, false)
    )

    fun joystick(): JoystickConfig = JoystickConfig(
        xFraction = 0.16f,
        yFraction = 0.70f,
        radiusDp = 65f,
        alpha = 0.75f,
        visible = true,
        deadzoneRatio = 0.30f
    )

    /** Имя виртуального устройства, выбранное из gamecontrollerdb.txt (запись platform:Android). */
    const val DEFAULT_CONTROLLER_NAME = "Xbox Wireless Controller"
}

/** Простая сериализация всей раскладки (кнопки + джойстик + имя контроллера) в JSON. */
data class GamepadLayout(
    val buttons: MutableList<ButtonConfig>,
    val joystick: JoystickConfig,
    var controllerName: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("controllerName", controllerName)
        put("joystick", joystick.toJson())
        val arr = JSONArray()
        buttons.forEach { arr.put(it.toJson()) }
        put("buttons", arr)
    }

    companion object {
        fun default(): GamepadLayout = GamepadLayout(
            DefaultLayout.buttons(),
            DefaultLayout.joystick(),
            DefaultLayout.DEFAULT_CONTROLLER_NAME
        )

        fun fromJson(json: JSONObject): GamepadLayout {
            val joystick = if (json.has("joystick")) {
                JoystickConfig.fromJson(json.getJSONObject("joystick"))
            } else {
                DefaultLayout.joystick()
            }
            val buttons = mutableListOf<ButtonConfig>()
            if (json.has("buttons")) {
                val arr = json.getJSONArray("buttons")
                for (i in 0 until arr.length()) {
                    ButtonConfig.fromJson(arr.getJSONObject(i))?.let { buttons.add(it) }
                }
            }
            if (buttons.isEmpty()) {
                buttons.addAll(DefaultLayout.buttons())
            }
            val name = json.optString("controllerName", DefaultLayout.DEFAULT_CONTROLLER_NAME)
            return GamepadLayout(buttons, joystick, name)
        }
    }
}
