package com.celesteoverlay.gamepad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.util.SparseArray
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

interface OverlayLayoutListener {
    /** Вызывается после перетаскивания элемента в режиме редактирования — пора сохранить раскладку. */
    fun onLayoutChanged()
}

/** 8 направлений джойстика + "в центре". hatX/hatY — то же самое направление для D-Pad (ABS_HAT0). */
enum class Direction(val dx: Int, val dy: Int, val hatX: Int, val hatY: Int) {
    NONE(0, 0, 0, 0),
    N(0, -1, 0, -1),
    NE(1, -1, 1, -1),
    E(1, 0, 1, 0),
    SE(1, 1, 1, 1),
    S(0, 1, 0, 1),
    SW(-1, 1, -1, 1),
    W(-1, 0, -1, 0),
    NW(-1, -1, -1, -1)
}

private sealed class TouchTarget {
    data class ButtonTarget(val button: ButtonConfig) : TouchTarget()
    object JoystickTarget : TouchTarget()
}

/**
 * Единый full-screen View поверх экрана. Всё рисуется вручную на Canvas, а мультитач
 * обрабатывается напрямую через MotionEvent (по pointerId), поэтому джойстик и
 * несколько кнопок можно держать одновременно — это принципиально для платформера.
 */
class GamepadOverlayView(
    context: Context,
    private val gamepad: UinputGamepad,
    val buttons: MutableList<ButtonConfig>,
    val joystick: JoystickConfig,
    private val listener: OverlayLayoutListener
) : View(context) {

    var editMode: Boolean = false
        set(value) {
            field = value
            if (value) releaseAllInputs()
            invalidate()
            // В edit-режиме окно должно ловить тач по всему экрану (нужно дотянуться
            // до любого элемента), в игровом — только внутри кружков кнопок/джойстика.
            requestLayout()
        }

    // pointerId -> на что именно указывает этот палец (кнопка / джойстик)
    private val activeTargets = SparseArray<TouchTarget>()

    // сколько пальцев одновременно держат конкретную кнопку (на случай наложения зон)
    private val pressCount = HashMap<GamepadAction, Int>()

    private var joystickPointerId = -1
    private var joystickKnobDx = 0f
    private var joystickKnobDy = 0f
    private var joystickDirection = Direction.NONE

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }
    private val joystickBasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val joystickKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val editOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.YELLOW
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    // Насколько шире реального радиуса круга ловится касание — общий коэффициент
    // используется и для хит-теста (handleDown), и для touchable-региона окна,
    // чтобы то, что реагирует на нажатие, всегда совпадало с тем, что реально ловит тач.
    private fun joystickHitRadiusPx(): Float = dp(joystick.radiusDp) * 1.5f
    private fun buttonHitRadiusPx(button: ButtonConfig): Float = dp(button.radiusDp) * 1.25f

    /**
     * Слушатель "внутренних отступов" окна. Это официальный механизм Android, которым
     * пользуются системные компоненты (например IME), чтобы часть full-screen окна была
     * прозрачна для тача. В игровом режиме мы сообщаем системе, что кликабелен только
     * union кружков кнопок/джойстика — всё остальное падает в окно ПОД нами (в игру или
     * систему). В edit-режиме отдаём под тач весь экран, чтобы удобно таскать элементы.
     * Работает вместе с флагом окна FLAG_NOT_TOUCH_MODAL, который выставляется в
     * OverlayService при создании окна.
     */
    private val insetsListener = ViewTreeObserver.OnComputeInternalInsetsListener { info ->
        if (editMode || width == 0 || height == 0) {
            info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_FRAME)
        } else {
            info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            info.touchableRegion.set(computeTouchableRegion())
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnComputeInternalInsetsListener(insetsListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnComputeInternalInsetsListener(insetsListener)
        super.onDetachedFromWindow()
    }

    /** Вызвать после того, как раскладка изменилась извне (например из MainActivity),
     *  чтобы система пересчитала "дырявую" область окна. */
    fun refreshTouchableRegion() {
        requestLayout()
    }

    private fun computeTouchableRegion(): Region {
        val region = Region()
        val clip = Region(0, 0, width, height)

        if (joystick.visible) {
            addCircle(region, clip, joystick.xFraction * width, joystick.yFraction * height, joystickHitRadiusPx())
        }
        for (button in buttons) {
            if (!button.visible) continue
            addCircle(region, clip, button.xFraction * width, button.yFraction * height, buttonHitRadiusPx(button))
        }
        return region
    }

    private fun addCircle(region: Region, clip: Region, cx: Float, cy: Float, radius: Float) {
        val path = Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }
        val circleRegion = Region()
        circleRegion.setPath(path, clip)
        region.op(circleRegion, Region.Op.UNION)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawJoystick(canvas)
        for (button in buttons) {
            if (!button.visible && !editMode) continue
            drawButton(canvas, button)
        }
    }

    private fun drawJoystick(canvas: Canvas) {
        if (!joystick.visible && !editMode) return
        val cx = joystick.xFraction * width
        val cy = joystick.yFraction * height
        val r = dp(joystick.radiusDp)

        joystickBasePaint.color = Color.parseColor("#3B2350")
        joystickBasePaint.alpha = (joystick.alpha * 255).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, joystickBasePaint)

        joystickKnobPaint.color = Color.parseColor("#E0304B")
        joystickKnobPaint.alpha = (joystick.alpha * 255).toInt().coerceIn(60, 255)
        val knobRadius = r * 0.45f
        canvas.drawCircle(cx + joystickKnobDx, cy + joystickKnobDy, knobRadius, joystickKnobPaint)

        if (editMode) {
            canvas.drawCircle(cx, cy, r, editOutlinePaint)
        }
    }

    private fun drawButton(canvas: Canvas, button: ButtonConfig) {
        val cx = button.xFraction * width
        val cy = button.yFraction * height
        val r = dp(button.radiusDp)

        val pressed = (pressCount[button.action] ?: 0) > 0
        val paint = if (pressed) pressedPaint else fillPaint
        paint.color = if (pressed) Color.parseColor("#E0304B") else Color.parseColor("#3B2350")
        val alphaBase = if (!button.visible) 0.35f else button.alpha
        paint.alpha = (alphaBase * 255).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, paint)

        textPaint.textSize = r * 0.42f
        textPaint.alpha = (alphaBase * 255).toInt().coerceIn(80, 255)
        val lines = button.label.split("\n")
        val lineHeight = textPaint.textSize * 1.15f
        val startY = cy - (lineHeight * (lines.size - 1) / 2f) + (textPaint.textSize * 0.32f)
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, cx, startY + index * lineHeight, textPaint)
        }

        if (editMode) {
            canvas.drawCircle(cx, cy, r, editOutlinePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                handleDown(event.getPointerId(idx), event.getX(idx), event.getY(idx))
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    handleMove(event.getPointerId(i), event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                handleUp(event.getPointerId(idx))
            }
            MotionEvent.ACTION_CANCEL -> releaseAllInputs()
        }
        invalidate()
        return true
    }

    private fun handleDown(pointerId: Int, x: Float, y: Float) {
        // Джойстик проверяем первым — у него более широкая зона захвата.
        if (joystick.visible || editMode) {
            val cx = joystick.xFraction * width
            val cy = joystick.yFraction * height
            if (hypot((x - cx).toDouble(), (y - cy).toDouble()) <= joystickHitRadiusPx()) {
                activeTargets.put(pointerId, TouchTarget.JoystickTarget)
                if (!editMode) {
                    joystickPointerId = pointerId
                    updateJoystickPosition(x, y)
                }
                return
            }
        }

        var best: ButtonConfig? = null
        var bestDist = Float.MAX_VALUE
        for (button in buttons) {
            if (!button.visible && !editMode) continue
            val cx = button.xFraction * width
            val cy = button.yFraction * height
            val dist = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
            if (dist <= buttonHitRadiusPx(button) && dist < bestDist) {
                best = button
                bestDist = dist
            }
        }
        val button = best ?: return
        activeTargets.put(pointerId, TouchTarget.ButtonTarget(button))
        if (!editMode) {
            pressButton(button)
        }
    }

    private fun handleMove(pointerId: Int, x: Float, y: Float) {
        when (val target = activeTargets.get(pointerId) ?: return) {
            is TouchTarget.JoystickTarget -> {
                if (editMode) {
                    joystick.xFraction = (x / width).coerceIn(0.03f, 0.97f)
                    joystick.yFraction = (y / height).coerceIn(0.03f, 0.97f)
                } else {
                    updateJoystickPosition(x, y)
                }
            }
            is TouchTarget.ButtonTarget -> {
                if (editMode) {
                    target.button.xFraction = (x / width).coerceIn(0.03f, 0.97f)
                    target.button.yFraction = (y / height).coerceIn(0.03f, 0.97f)
                }
                // В игровом режиме сдвиг пальца в пределах уже нажатой кнопки не меняет
                // состояние: down/up на конкретной кнопке обрабатываются отдельно.
            }
        }
    }

    private fun handleUp(pointerId: Int) {
        val target = activeTargets.get(pointerId) ?: return
        activeTargets.remove(pointerId)
        when (target) {
            is TouchTarget.JoystickTarget -> {
                if (editMode) {
                    listener.onLayoutChanged()
                } else if (pointerId == joystickPointerId) {
                    joystickPointerId = -1
                    resetJoystick()
                }
            }
            is TouchTarget.ButtonTarget -> {
                if (editMode) {
                    listener.onLayoutChanged()
                } else {
                    releaseButton(target.button)
                }
            }
        }
    }

    private fun pressButton(button: ButtonConfig) {
        val count = (pressCount[button.action] ?: 0) + 1
        pressCount[button.action] = count
        if (count == 1) {
            gamepad.sendKey(button.action.uinputCode, true)
        }
    }

    private fun releaseButton(button: ButtonConfig) {
        val count = ((pressCount[button.action] ?: 1) - 1).coerceAtLeast(0)
        pressCount[button.action] = count
        if (count == 0) {
            gamepad.sendKey(button.action.uinputCode, false)
        }
    }

    private fun updateJoystickPosition(x: Float, y: Float) {
        val cx = joystick.xFraction * width
        val cy = joystick.yFraction * height
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val maxDist = dp(joystick.radiusDp)
        val clamped = min(dist, maxDist)

        if (dist > 0.001f) {
            joystickKnobDx = dx / dist * clamped
            joystickKnobDy = dy / dist * clamped
        } else {
            joystickKnobDx = 0f
            joystickKnobDy = 0f
        }

        val deadzonePx = maxDist * joystick.deadzoneRatio
        val newDirection = if (dist < deadzonePx) {
            Direction.NONE
        } else {
            directionFromAngle(atan2(dy.toDouble(), dx.toDouble()))
        }
        if (newDirection != joystickDirection) {
            joystickDirection = newDirection
            sendJoystickDirection(newDirection)
        }
    }

    private fun resetJoystick() {
        joystickKnobDx = 0f
        joystickKnobDy = 0f
        if (joystickDirection != Direction.NONE) {
            joystickDirection = Direction.NONE
            sendJoystickDirection(Direction.NONE)
        }
    }

    private fun sendJoystickDirection(direction: Direction) {
        val max = gamepad.axisMax()
        gamepad.sendDirection(
            stickX = direction.dx * max,
            stickY = direction.dy * max,
            hatX = direction.hatX,
            hatY = direction.hatY
        )
    }

    /** Угол (система координат экрана: X вправо, Y вниз) -> одна из 8 позиций джойстика. */
    private fun directionFromAngle(angleRad: Double): Direction {
        var deg = Math.toDegrees(angleRad)
        if (deg < 0) deg += 360.0
        val sector = ((deg + 22.5) / 45.0).toInt() % 8
        return when (sector) {
            0 -> Direction.E
            1 -> Direction.SE
            2 -> Direction.S
            3 -> Direction.SW
            4 -> Direction.W
            5 -> Direction.NW
            6 -> Direction.N
            7 -> Direction.NE
            else -> Direction.NONE
        }
    }

    /** Отпускает все зажатые кнопки и центрирует джойстик. Вызывается при остановке/смене режима. */
    fun releaseAllInputs() {
        for ((action, count) in pressCount) {
            if (count > 0) {
                gamepad.sendKey(action.uinputCode, false)
            }
        }
        pressCount.clear()
        activeTargets.clear()
        joystickPointerId = -1
        resetJoystick()
        invalidate()
    }
}
