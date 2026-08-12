package com.celesteoverlay.gamepad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import org.json.JSONObject

/**
 * Foreground-сервис. Отвечает за:
 *  1) поднятие виртуального геймпада (UinputGamepad, через root);
 *  2) полноэкранное overlay-окно с кнопками/джойстиком (GamepadOverlayView);
 *  3) приём команд от MainActivity через Intent-действия (без bindService — проще и надёжнее).
 */
class OverlayService : Service(), OverlayLayoutListener {

    companion object {
        const val ACTION_START = "com.celesteoverlay.gamepad.action.START"
        const val ACTION_STOP = "com.celesteoverlay.gamepad.action.STOP"
        const val ACTION_SET_EDIT_MODE = "com.celesteoverlay.gamepad.action.SET_EDIT_MODE"
        const val ACTION_APPLY_LAYOUT = "com.celesteoverlay.gamepad.action.APPLY_LAYOUT"
        const val ACTION_RESET_LAYOUT = "com.celesteoverlay.gamepad.action.RESET_LAYOUT"
        const val ACTION_GAMEPAD_ERROR = "com.celesteoverlay.gamepad.action.GAMEPAD_ERROR"

        const val EXTRA_EDIT_MODE = "extra_edit_mode"
        const val EXTRA_LAYOUT_JSON = "extra_layout_json"

        const val CHANNEL_ID = "celeste_gamepad_channel"
        const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isEditMode: Boolean = false
            private set
    }

    private var windowManager: WindowManager? = null
    private var overlayView: GamepadOverlayView? = null
    private var gamepad: UinputGamepad? = null
    private var layout: GamepadLayout? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_EDIT_MODE -> {
                val edit = intent.getBooleanExtra(EXTRA_EDIT_MODE, false)
                applyEditMode(edit)
                return START_STICKY
            }
            ACTION_APPLY_LAYOUT -> {
                val json = intent.getStringExtra(EXTRA_LAYOUT_JSON)
                if (json != null) {
                    applyLayout(GamepadLayout.fromJson(JSONObject(json)))
                }
                return START_STICKY
            }
            ACTION_RESET_LAYOUT -> {
                applyLayout(LayoutStore.reset(this))
                return START_STICKY
            }
            else -> {
                if (overlayView == null) {
                    startOverlay()
                }
                return START_STICKY
            }
        }
    }

    private fun startOverlay() {
        val currentLayout = LayoutStore.load(this)
        layout = currentLayout

        val gp = UinputGamepad(currentLayout.controllerName)
        gamepad = gp

        startForeground(NOTIFICATION_ID, buildNotification())
        isRunning = true

        // Запуск root-процесса и регистрация устройства могут занять ~0.5с — не блокируем UI-поток.
        Thread {
            val ok = gp.start()
            mainHandler.post {
                if (ok) {
                    attachOverlayView(currentLayout, gp)
                } else {
                    sendBroadcast(Intent(ACTION_GAMEPAD_ERROR).setPackage(packageName))
                    stopOverlay()
                    stopSelf()
                }
            }
        }.start()
    }

    private fun attachOverlayView(currentLayout: GamepadLayout, gp: UinputGamepad) {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val view = GamepadOverlayView(this, gp, currentLayout.buttons, currentLayout.joystick, this)
        view.editMode = isEditMode
        overlayView = view

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                // Позволяет тачам за пределами touchable-региона (см. GamepadOverlayView.
                // insetsListener) уходить в окно ниже — в игру или на рабочий стол —
                // вместо того чтобы "теряться" в нашем полноэкранном окне.
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START

        wm.addView(view, params)
    }

    private fun applyEditMode(edit: Boolean) {
        isEditMode = edit
        overlayView?.editMode = edit
        updateNotification()
    }

    private fun applyLayout(newLayout: GamepadLayout) {
        layout = newLayout
        LayoutStore.save(this, newLayout)

        val view = overlayView ?: return
        view.buttons.clear()
        view.buttons.addAll(newLayout.buttons)
        view.joystick.xFraction = newLayout.joystick.xFraction
        view.joystick.yFraction = newLayout.joystick.yFraction
        view.joystick.radiusDp = newLayout.joystick.radiusDp
        view.joystick.alpha = newLayout.joystick.alpha
        view.joystick.visible = newLayout.joystick.visible
        view.joystick.deadzoneRatio = newLayout.joystick.deadzoneRatio
        view.invalidate()
        // Кнопки могли сдвинуться/поменять размер или видимость — пересчитываем,
        // какая часть экрана сейчас реально ловит тач.
        view.refreshTouchableRegion()
    }

    /** Вызывается из GamepadOverlayView после перетаскивания элемента в edit-режиме. */
    override fun onLayoutChanged() {
        layout?.let { LayoutStore.save(this, it) }
    }

    private fun stopOverlay() {
        isRunning = false
        overlayView?.releaseAllInputs()
        overlayView?.let {
            try {
                windowManager?.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        gamepad?.stop()
        gamepad = null
    }

    override fun onDestroy() {
        stopOverlay()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, OverlayService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, OverlayService::class.java)
            .setAction(ACTION_SET_EDIT_MODE)
            .putExtra(EXTRA_EDIT_MODE, !isEditMode)
        val togglePending = PendingIntent.getService(
            this, 2, toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val editLabel = if (isEditMode) getString(R.string.notif_action_play) else getString(R.string.notif_action_edit)

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(if (isEditMode) getString(R.string.notif_text_edit) else getString(R.string.notif_text_play))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .addAction(R.drawable.ic_notification, editLabel, togglePending)
            .addAction(R.drawable.ic_notification, getString(R.string.notif_action_stop), stopPending)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }
}
