package com.celesteoverlay.gamepad

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream

/**
 * Создаёт настоящее виртуальное Linux input-устройство ("геймпад") через системный
 * инструмент /system/bin/uinput, запущенный от root (su -c "uinput -").
 *
 * Мы отправляем ровно те же коды клавиш/осей (BTN_A, BTN_B, ABS_X, ABS_HAT0X ...),
 * что и настоящий физический геймпад, поэтому Android InputManager и, соответственно,
 * Celeste видят обычное игровое устройство — никаких патчей самой игры не требуется.
 *
 * Формат команд uinput (JSON через stdin) описан здесь:
 * https://android.googlesource.com/platform/frameworks/base/+/master/cmds/uinput/README.md
 */
class UinputGamepad(private val deviceName: String) {

    companion object {
        private const val TAG = "UinputGamepad"
        private const val DEVICE_ID = 1

        // Диапазон осей стика — как у типичного физического геймпада (16-битный signed).
        private const val AXIS_MIN = -32767
        private const val AXIS_MAX = 32767

        // VID/PID произвольные (Xbox-совместимые), нужны только для "внешнего вида" устройства.
        private const val VENDOR_ID = 0x045e
        private const val PRODUCT_ID = 0x02fd
    }

    @Volatile
    var isRunning: Boolean = false
        private set

    private var process: Process? = null
    private var stdin: OutputStream? = null
    private val writeLock = Any()

    /** Запускает su -c "uinput -" и регистрирует виртуальное устройство. Возвращает true при успехе. */
    fun start(): Boolean {
        return try {
            val pb = ProcessBuilder("su", "-c", "uinput -")
            pb.redirectErrorStream(true)
            process = pb.start()
            stdin = process!!.outputStream
            drainOutputAsync()
            sendRegisterCommand()
            isRunning = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось запустить uinput от root", e)
            isRunning = false
            false
        }
    }

    /** Останавливает процесс — закрытие stdin (EOF) автоматически отменяет регистрацию устройства. */
    fun stop() {
        synchronized(writeLock) {
            isRunning = false
            try {
                stdin?.flush()
                stdin?.close()
            } catch (_: Exception) {
            }
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
            stdin = null
            process = null
        }
    }

    /** Нажатие/отпускание цифровой кнопки (BTN_A, BTN_START, ...). */
    fun sendKey(uinputCode: String, pressed: Boolean) {
        if (!isRunning) return
        val events = JSONArray().apply {
            put("EV_KEY"); put(uinputCode); put(if (pressed) 1 else 0)
            put("EV_SYN"); put("SYN_REPORT"); put(0)
        }
        write(injectCommand(events))
    }

    /**
     * Обновляет левый стик (ABS_X/ABS_Y) и параллельно дублирует направление на HAT0
     * (крестовину), чтобы движение работало вне зависимости от того, что именно
     * читает движок игры — стик или D-Pad. Значения -1/0/1 для hatX/hatY.
     */
    fun sendDirection(stickX: Int, stickY: Int, hatX: Int, hatY: Int) {
        if (!isRunning) return
        val events = JSONArray().apply {
            put("EV_ABS"); put("ABS_X"); put(stickX)
            put("EV_ABS"); put("ABS_Y"); put(stickY)
            put("EV_ABS"); put("ABS_HAT0X"); put(hatX)
            put("EV_ABS"); put("ABS_HAT0Y"); put(hatY)
            put("EV_SYN"); put("SYN_REPORT"); put(0)
        }
        write(injectCommand(events))
    }

    fun axisMax(): Int = AXIS_MAX
    fun axisMin(): Int = AXIS_MIN

    private fun sendRegisterCommand() {
        val configuration = JSONArray().apply {
            put(JSONObject().apply {
                put("type", "UI_SET_EVBIT")
                put("data", JSONArray(listOf("EV_KEY", "EV_ABS")))
            })
            put(JSONObject().apply {
                put("type", "UI_SET_KEYBIT")
                put(
                    "data",
                    JSONArray(
                        listOf(
                            "BTN_A", "BTN_B", "BTN_X", "BTN_Y",
                            "BTN_TL", "BTN_TR", "BTN_TL2", "BTN_TR2",
                            "BTN_START", "BTN_SELECT", "BTN_THUMBL", "BTN_MODE",
                            "BTN_DPAD_UP", "BTN_DPAD_DOWN", "BTN_DPAD_LEFT", "BTN_DPAD_RIGHT"
                        )
                    )
                )
            })
            put(JSONObject().apply {
                put("type", "UI_SET_ABSBIT")
                put("data", JSONArray(listOf("ABS_X", "ABS_Y", "ABS_HAT0X", "ABS_HAT0Y")))
            })
        }

        val absInfo = JSONArray().apply {
            put(absEntry("ABS_X", AXIS_MIN, AXIS_MAX, fuzz = 16, flat = 128))
            put(absEntry("ABS_Y", AXIS_MIN, AXIS_MAX, fuzz = 16, flat = 128))
            put(absEntry("ABS_HAT0X", -1, 1, fuzz = 0, flat = 0))
            put(absEntry("ABS_HAT0Y", -1, 1, fuzz = 0, flat = 0))
        }

        val register = JSONObject().apply {
            put("id", DEVICE_ID)
            put("command", "register")
            put("name", deviceName)
            put("vid", VENDOR_ID)
            put("pid", PRODUCT_ID)
            put("bus", "bluetooth")
            put("configuration", configuration)
            put("abs_info", absInfo)
        }

        write(register.toString())
        // Даём input-стеку Android время зарегистрировать устройство,
        // иначе первые несколько событий будут потеряны (см. README uinput).
        try {
            Thread.sleep(450)
        } catch (_: InterruptedException) {
        }
    }

    private fun absEntry(code: String, min: Int, max: Int, fuzz: Int, flat: Int): JSONObject =
        JSONObject().apply {
            put("code", code)
            put("info", JSONObject().apply {
                put("value", 0)
                put("minimum", min)
                put("maximum", max)
                put("fuzz", fuzz)
                put("flat", flat)
                put("resolution", 0)
            })
        }

    private fun injectCommand(events: JSONArray): String =
        JSONObject().apply {
            put("id", DEVICE_ID)
            put("command", "inject")
            put("events", events)
        }.toString()

    private fun write(payload: String) {
        synchronized(writeLock) {
            try {
                val out = stdin ?: return
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.write('\n'.code)
                out.flush()
            } catch (e: Exception) {
                Log.e(TAG, "Ошибка записи в uinput (root мог отозвать доступ?)", e)
                isRunning = false
            }
        }
    }

    /** Читаем и логируем stdout процесса в фоне, чтобы не переполнить системный буфер. */
    private fun drainOutputAsync() {
        val proc = process ?: return
        Thread {
            try {
                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    Log.d(TAG, "uinput: $line")
                }
            } catch (_: Exception) {
                // Процесс завершился — нормальная ситуация при остановке сервиса.
            }
        }.start()
    }
}
