package com.celesteoverlay.gamepad

import android.content.Context
import org.json.JSONObject

/** Хранит текущую раскладку оверлея (кнопки, джойстик, имя геймпада) в SharedPreferences. */
object LayoutStore {

    private const val PREFS_NAME = "celeste_gamepad_prefs"
    private const val KEY_LAYOUT = "layout_json"

    fun load(context: Context): GamepadLayout {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LAYOUT, null) ?: return GamepadLayout.default()
        return try {
            GamepadLayout.fromJson(JSONObject(raw))
        } catch (e: Exception) {
            GamepadLayout.default()
        }
    }

    fun save(context: Context, layout: GamepadLayout) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LAYOUT, layout.toJson().toString()).apply()
    }

    fun reset(context: Context): GamepadLayout {
        val layout = GamepadLayout.default()
        save(context, layout)
        return layout
    }
}
