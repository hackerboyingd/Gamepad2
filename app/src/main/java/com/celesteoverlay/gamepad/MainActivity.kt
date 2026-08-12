package com.celesteoverlay.gamepad

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity() {

    private lateinit var textRootStatus: TextView
    private lateinit var textOverlayStatus: TextView
    private lateinit var buttonGrantOverlay: Button
    private lateinit var editControllerName: EditText
    private lateinit var buttonToggleService: Button
    private lateinit var buttonToggleEditMode: Button
    private lateinit var buttonResetLayout: Button
    private lateinit var buttonsContainer: LinearLayout

    private lateinit var layout: GamepadLayout

    private val errorReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            Toast.makeText(
                context,
                "Не удалось запустить виртуальный геймпад. Проверьте root-доступ (su).",
                Toast.LENGTH_LONG
            ).show()
            refreshStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        textRootStatus = findViewById(R.id.textRootStatus)
        textOverlayStatus = findViewById(R.id.textOverlayStatus)
        buttonGrantOverlay = findViewById(R.id.buttonGrantOverlay)
        editControllerName = findViewById(R.id.editControllerName)
        buttonToggleService = findViewById(R.id.buttonToggleService)
        buttonToggleEditMode = findViewById(R.id.buttonToggleEditMode)
        buttonResetLayout = findViewById(R.id.buttonResetLayout)
        buttonsContainer = findViewById(R.id.buttonsContainer)

        layout = LayoutStore.load(this)
        editControllerName.setText(layout.controllerName)

        buttonGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        buttonToggleService.setOnClickListener { onToggleService() }
        buttonToggleEditMode.setOnClickListener { onToggleEditMode() }
        buttonResetLayout.setOnClickListener { onResetLayout() }

        editControllerName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val name = editControllerName.text.toString().ifBlank { DefaultLayout.DEFAULT_CONTROLLER_NAME }
                layout.controllerName = name
                LayoutStore.save(this, layout)
                if (OverlayService.isRunning) {
                    Toast.makeText(
                        this,
                        "Имя устройства применится после перезапуска геймпада",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        rebuildButtonRows()
        requestNotificationPermissionIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(OverlayService.ACTION_GAMEPAD_ERROR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // На Android 13+ обязательно явно указывать экспортируемость ресивера.
            // Наш broadcast отправляется только внутри своего пакета (setPackage),
            // поэтому регистрируем как НЕ экспортируемый.
            registerReceiver(errorReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(errorReceiver, filter)
        }
        refreshStatus()
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(errorReceiver)
        } catch (_: Exception) {
        }
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        textOverlayStatus.text = if (overlayOk) {
            getString(R.string.status_overlay_ok)
        } else {
            getString(R.string.status_overlay_missing)
        }
        buttonGrantOverlay.isEnabled = !overlayOk

        Thread {
            val rootOk = RootUtils.isRootAvailable()
            runOnUiThread {
                textRootStatus.text = if (rootOk) {
                    getString(R.string.status_root_ok)
                } else {
                    getString(R.string.status_root_missing)
                }
            }
        }.start()

        val running = OverlayService.isRunning
        buttonToggleService.text = if (running) {
            getString(R.string.btn_stop_service)
        } else {
            getString(R.string.btn_start_service)
        }
        buttonToggleEditMode.isEnabled = running
        buttonToggleEditMode.text = if (OverlayService.isEditMode) {
            getString(R.string.btn_edit_mode_on)
        } else {
            getString(R.string.btn_edit_mode_off)
        }
    }

    private fun onToggleService() {
        if (OverlayService.isRunning) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
        } else {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Сначала выдайте разрешение на оверлей", Toast.LENGTH_SHORT).show()
                return
            }
            val name = editControllerName.text.toString().ifBlank { DefaultLayout.DEFAULT_CONTROLLER_NAME }
            layout.controllerName = name
            LayoutStore.save(this, layout)

            val intent = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
        buttonToggleService.postDelayed({ refreshStatus() }, 700)
    }

    private fun onToggleEditMode() {
        val newEdit = !OverlayService.isEditMode
        startService(
            Intent(this, OverlayService::class.java)
                .setAction(OverlayService.ACTION_SET_EDIT_MODE)
                .putExtra(OverlayService.EXTRA_EDIT_MODE, newEdit)
        )
        buttonToggleEditMode.postDelayed({ refreshStatus() }, 150)
    }

    private fun onResetLayout() {
        layout = LayoutStore.reset(this)
        editControllerName.setText(layout.controllerName)
        rebuildButtonRows()
        if (OverlayService.isRunning) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_RESET_LAYOUT))
        }
        Toast.makeText(this, "Раскладка сброшена к значениям по умолчанию", Toast.LENGTH_SHORT).show()
    }

    /** Сохраняет текущую раскладку и, если сервис уже запущен, мгновенно применяет её к оверлею. */
    private fun persistAndPush() {
        LayoutStore.save(this, layout)
        if (OverlayService.isRunning) {
            val intent = Intent(this, OverlayService::class.java)
                .setAction(OverlayService.ACTION_APPLY_LAYOUT)
                .putExtra(OverlayService.EXTRA_LAYOUT_JSON, layout.toJson().toString())
            startService(intent)
        }
    }

    private fun rebuildButtonRows() {
        buttonsContainer.removeAllViews()
        buttonsContainer.addView(buildJoystickRow())
        for (button in layout.buttons) {
            buttonsContainer.addView(buildButtonRow(button))
        }
    }

    private fun buildJoystickRow(): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_button_row, buttonsContainer, false)
        val label = row.findViewById<TextView>(R.id.textButtonLabel)
        val switchVisible = row.findViewById<Switch>(R.id.switchVisible)
        val seekX = row.findViewById<SeekBar>(R.id.seekX)
        val seekY = row.findViewById<SeekBar>(R.id.seekY)
        val seekSize = row.findViewById<SeekBar>(R.id.seekSize)
        val seekAlpha = row.findViewById<SeekBar>(R.id.seekAlpha)

        val joystick = layout.joystick
        label.text = "Джойстик (движение, 8 позиций)"
        switchVisible.isChecked = joystick.visible
        seekX.progress = fractionToProgress(joystick.xFraction)
        seekY.progress = fractionToProgress(joystick.yFraction)
        seekSize.progress = radiusToProgress(joystick.radiusDp)
        seekAlpha.progress = alphaToProgress(joystick.alpha)

        switchVisible.setOnCheckedChangeListener { _, checked ->
            joystick.visible = checked
            persistAndPush()
        }
        seekX.setOnSeekBarChangeListener(simpleSeekListener { p ->
            joystick.xFraction = progressToFraction(p); persistAndPush()
        })
        seekY.setOnSeekBarChangeListener(simpleSeekListener { p ->
            joystick.yFraction = progressToFraction(p); persistAndPush()
        })
        seekSize.setOnSeekBarChangeListener(simpleSeekListener { p ->
            joystick.radiusDp = progressToRadius(p); persistAndPush()
        })
        seekAlpha.setOnSeekBarChangeListener(simpleSeekListener { p ->
            joystick.alpha = progressToAlpha(p); persistAndPush()
        })

        return row
    }

    private fun buildButtonRow(button: ButtonConfig): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_button_row, buttonsContainer, false)
        val label = row.findViewById<TextView>(R.id.textButtonLabel)
        val switchVisible = row.findViewById<Switch>(R.id.switchVisible)
        val seekX = row.findViewById<SeekBar>(R.id.seekX)
        val seekY = row.findViewById<SeekBar>(R.id.seekY)
        val seekSize = row.findViewById<SeekBar>(R.id.seekSize)
        val seekAlpha = row.findViewById<SeekBar>(R.id.seekAlpha)

        label.text = button.label.replace("\n", " — ")
        switchVisible.isChecked = button.visible
        seekX.progress = fractionToProgress(button.xFraction)
        seekY.progress = fractionToProgress(button.yFraction)
        seekSize.progress = radiusToProgress(button.radiusDp)
        seekAlpha.progress = alphaToProgress(button.alpha)

        switchVisible.setOnCheckedChangeListener { _, checked ->
            button.visible = checked
            persistAndPush()
        }
        seekX.setOnSeekBarChangeListener(simpleSeekListener { p ->
            button.xFraction = progressToFraction(p); persistAndPush()
        })
        seekY.setOnSeekBarChangeListener(simpleSeekListener { p ->
            button.yFraction = progressToFraction(p); persistAndPush()
        })
        seekSize.setOnSeekBarChangeListener(simpleSeekListener { p ->
            button.radiusDp = progressToRadius(p); persistAndPush()
        })
        seekAlpha.setOnSeekBarChangeListener(simpleSeekListener { p ->
            button.alpha = progressToAlpha(p); persistAndPush()
        })

        return row
    }

    private fun simpleSeekListener(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    }

    private fun fractionToProgress(f: Float): Int = (f * 100f).toInt().coerceIn(0, 100)
    private fun progressToFraction(p: Int): Float = p / 100f

    // Радиус кнопок/джойстика в dp: диапазон слайдера покрывает и мелкие кнопки, и крупный джойстик.
    private fun radiusToProgress(radius: Float): Int = (((radius - 15f) / 75f) * 100f).toInt().coerceIn(0, 100)
    private fun progressToRadius(p: Int): Float = 15f + (p / 100f) * 75f

    private fun alphaToProgress(alpha: Float): Int = (((alpha - 0.1f) / 0.9f) * 100f).toInt().coerceIn(0, 100)
    private fun progressToAlpha(p: Int): Float = 0.1f + (p / 100f) * 0.9f

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }
}
