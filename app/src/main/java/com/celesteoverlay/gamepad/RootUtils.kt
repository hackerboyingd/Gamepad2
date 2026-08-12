package com.celesteoverlay.gamepad

import java.io.BufferedReader
import java.io.InputStreamReader

/** Проверка доступности root (su) — нужен для работы с /dev/uinput через бинарь uinput. */
object RootUtils {

    fun isRootAvailable(): Boolean {
        return try {
            val process = ProcessBuilder("su", "-c", "id").start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).readText()
            process.waitFor()
            output.contains("uid=0")
        } catch (e: Exception) {
            false
        }
    }
}
