package com.nytefall.padmouse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Gamepad -> mouse.
 *
 * - Buttons: received through accessibility key filtering (flagRequestFilterKeyEvents / onKeyEvent).
 * - Analog sticks: joystick MotionEvents are NOT delivered to accessibility services before Android 14,
 *   so we keep a tiny 1x1 *focusable but not touchable* accessibility overlay window. Joystick events
 *   go to the focused window, i.e. ours, while touches still reach the app below.
 *   On Android 14+ we additionally ask for SOURCE_JOYSTICK via motionEventSources/onMotionEvent and,
 *   once that delivers events, drop the focus-stealing capture window.
 * - Clicks/scrolls: dispatchGesture at the pointer position.
 */
class PadMouseService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        @Volatile var instance: PadMouseService? = null
        @Volatile var lastInput: String = "-"

        private const val DEADZONE = 0.15f
        private const val LONG_PRESS_MS = 450L
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var cursorView: CursorView? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private var captureView: View? = null
    private var a11yMotionWorks = false

    private var screenW = 1080
    private var screenH = 2408
    private var px = 540f
    private var py = 1200f

    // Current axis state (already deadzoned, -1..1)
    private var lx = 0f; private var ly = 0f
    private var rx = 0f; private var ry = 0f
    private var hatX = 0f; private var hatY = 0f
    private var precision = false

    private var mouseMode = true
    private var looping = false
    private var lastFrameNs = 0L
    private var lastScrollMs = 0L
    private var lastHatScrollMs = 0L

    private var crossDown = false
    private var crossLongFired = false
    private val crossLongPress = Runnable {
        if (crossDown) { crossLongFired = true; longPress() }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = Prefs.get(this)
        prefs.registerOnSharedPreferenceChangeListener(this)
        updateScreenSize()
        px = screenW / 2f; py = screenH / 2f

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                serviceInfo = serviceInfo.apply { motionEventSources = InputDevice.SOURCE_JOYSTICK }
            } catch (t: Throwable) { /* fall back to capture window */ }
        }
        applyState()
    }

    override fun onDestroy() {
        teardown()
        instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        teardown()
        instance = null
        return super.onUnbind(intent)
    }

    private fun teardown() {
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(this)
        removeCursor(); removeCapture()
        looping = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenSize()
        px = px.coerceIn(0f, screenW - 1f); py = py.coerceIn(0f, screenH - 1f)
        moveCursorView()
    }

    override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
        if (key == Prefs.KEY_ENABLED) applyState()
    }

    private val active get() = Prefs.enabled(prefs) && mouseMode

    private fun applyState() {
        if (active) { addCursor(); if (!a11yMotionWorks) addCapture() }
        else { removeCursor(); removeCapture(); resetAxes() }
    }

    @Suppress("DEPRECATION")
    private fun updateScreenSize() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val m = DisplayMetrics()
        display.getRealMetrics(m)
        screenW = m.widthPixels; screenH = m.heightPixels
    }

    // ---------------------------------------------------------------- overlays

    private fun baseParams(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun addCursor() {
        if (cursorView != null) return
        val v = CursorView(this)
        val p = baseParams(
            v.widthPx, v.heightPx,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        cursorView = v; cursorParams = p
        positionParams()
        try { wm.addView(v, p) } catch (t: Throwable) { cursorView = null; cursorParams = null }
    }

    private fun removeCursor() {
        cursorView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        cursorView = null; cursorParams = null
    }

    private fun positionParams() {
        val v = cursorView ?: return
        val p = cursorParams ?: return
        p.x = (px - v.tip).toInt(); p.y = (py - v.tip).toInt()
    }

    private fun moveCursorView() {
        val v = cursorView ?: return
        positionParams()
        try { wm.updateViewLayout(v, cursorParams) } catch (_: Throwable) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addCapture() {
        if (captureView != null) return
        val v = object : View(this) {
            override fun onGenericMotionEvent(event: MotionEvent): Boolean =
                handleMotion(event) || super.onGenericMotionEvent(event)
        }
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        val p = baseParams(
            1, 1,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        p.x = 0; p.y = 0
        captureView = v
        try {
            wm.addView(v, p)
            v.post { v.requestFocus() }
        } catch (t: Throwable) { captureView = null }
    }

    private fun removeCapture() {
        captureView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        captureView = null
    }

    // ---------------------------------------------------------------- motion (sticks)

    override fun onMotionEvent(event: MotionEvent) {
        // Android 14+: joystick events delivered directly to the service.
        if (handleMotion(event) && !a11yMotionWorks) {
            a11yMotionWorks = true
            handler.post { removeCapture() }
        }
    }

    private fun axis(e: MotionEvent, dev: InputDevice?, a: Int): Float {
        val range = dev?.getMotionRange(a, e.source) ?: return 0f
        val v = e.getAxisValue(a)
        val dz = max(range.flat, DEADZONE)
        if (abs(v) <= dz) return 0f
        // rescale so movement starts smoothly at the deadzone edge
        val s = (abs(v) - dz) / (1f - dz)
        return (if (v < 0) -s else s).coerceIn(-1f, 1f)
    }

    /** Returns true if the event was a joystick event we consumed. */
    fun handleMotion(e: MotionEvent): Boolean {
        if (e.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK ||
            e.actionMasked != MotionEvent.ACTION_MOVE) return false
        if (!active) { resetAxes(); return true }
        val dev = e.device
        lx = axis(e, dev, MotionEvent.AXIS_X)
        ly = axis(e, dev, MotionEvent.AXIS_Y)
        // DS4 (BT and USB) on Android: right stick = AXIS_Z / AXIS_RZ. Some mappings use RX/RY.
        val hasZ = dev?.getMotionRange(MotionEvent.AXIS_Z, e.source) != null &&
            dev.getMotionRange(MotionEvent.AXIS_RZ, e.source) != null
        if (hasZ) {
            rx = axis(e, dev, MotionEvent.AXIS_Z); ry = axis(e, dev, MotionEvent.AXIS_RZ)
        } else {
            rx = axis(e, dev, MotionEvent.AXIS_RX); ry = axis(e, dev, MotionEvent.AXIS_RY)
        }
        // D-pad on DS4 arrives as hat axes.
        hatX = e.getAxisValue(MotionEvent.AXIS_HAT_X)
        hatY = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
        lastInput = "stick L(%.2f, %.2f) R(%.2f, %.2f) hat(%.0f, %.0f) — %s".format(
            lx, ly, rx, ry, hatX, hatY, dev?.name ?: "?")
        if (abs(hatX) < 0.5f && abs(hatY) < 0.5f) lastHatScrollMs = 0L
        startLoop()
        return true
    }

    private fun resetAxes() { lx = 0f; ly = 0f; rx = 0f; ry = 0f; hatX = 0f; hatY = 0f }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!looping) return
            val dt = if (lastFrameNs == 0L) 0.016f
                     else ((frameTimeNanos - lastFrameNs) / 1e9f).coerceIn(0f, 0.05f)
            lastFrameNs = frameTimeNanos
            tick(dt)
            if (lx == 0f && ly == 0f && rx == 0f && ry == 0f && hatX == 0f && hatY == 0f) {
                looping = false; lastFrameNs = 0L
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private fun startLoop() {
        if (looping) return
        looping = true; lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun tick(dt: Float) {
        // Pointer: speed 1..100 -> 300..3300 px/s at full tilt, quadratic curve for precision.
        if (lx != 0f || ly != 0f) {
            var maxSpeed = 300f + Prefs.speed(prefs) * 30f
            if (precision) maxSpeed *= 0.3f
            px = (px + lx * abs(lx) * maxSpeed * dt).coerceIn(0f, screenW - 1f)
            py = (py + ly * abs(ly) * maxSpeed * dt).coerceIn(0f, screenH - 1f)
            moveCursorView()
        }
        val now = SystemClock.uptimeMillis()
        // Right stick: repeated swipes, faster repeat when pushed further.
        val mag = max(abs(rx), abs(ry))
        if (mag > 0.3f) {
            val interval = (700 - 450 * mag).toLong()
            if (now - lastScrollMs >= interval) {
                lastScrollMs = now
                if (abs(ry) >= abs(rx)) scroll(0f, if (ry > 0) 1f else -1f)
                else scroll(if (rx > 0) 1f else -1f, 0f)
            }
        }
        // D-pad (hat): one scroll per press, then repeat every 400 ms while held.
        if (abs(hatX) >= 0.5f || abs(hatY) >= 0.5f) {
            if (lastHatScrollMs == 0L || now - lastHatScrollMs >= 400) {
                lastHatScrollMs = now
                if (abs(hatY) >= abs(hatX)) scroll(0f, if (hatY > 0) 1f else -1f)
                else scroll(if (hatX > 0) 1f else -1f, 0f)
            }
        }
    }

    // ---------------------------------------------------------------- keys (buttons)

    private fun isFromGamepad(e: KeyEvent): Boolean {
        if (KeyEvent.isGamepadButton(e.keyCode)) return true
        val src = e.device?.sources ?: e.source
        return (src and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD) ||
            (src and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (!::prefs.isInitialized || !Prefs.enabled(prefs) || !isFromGamepad(e)) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        val first = down && e.repeatCount == 0
        lastInput = "key ${KeyEvent.keyCodeToString(e.keyCode)} ${if (down) "down" else "up"} — ${e.device?.name ?: "?"}"

        // L3 toggles mouse mode even while it is off (so the pad can be used in games).
        if (e.keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL) {
            if (first) {
                mouseMode = !mouseMode
                applyState()
                Toast.makeText(this, if (mouseMode) "PadMouse: ON" else "PadMouse: OFF (L3 to resume)",
                    Toast.LENGTH_SHORT).show()
            }
            return true
        }
        if (!mouseMode) return false

        when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> { // Cross: tap, hold = long press
                if (first) {
                    crossDown = true; crossLongFired = false
                    cursorView?.clicking = true
                    handler.postDelayed(crossLongPress, LONG_PRESS_MS)
                } else if (e.action == KeyEvent.ACTION_UP) {
                    handler.removeCallbacks(crossLongPress)
                    cursorView?.clicking = false
                    if (crossDown && !crossLongFired) tap()
                    crossDown = false
                }
            }
            KeyEvent.KEYCODE_BUTTON_R2 -> if (first) tap()
            KeyEvent.KEYCODE_BUTTON_B -> if (first) performGlobalAction(GLOBAL_ACTION_BACK)
            KeyEvent.KEYCODE_BUTTON_X -> if (first) longPress()
            KeyEvent.KEYCODE_BUTTON_Y -> if (first) performGlobalAction(GLOBAL_ACTION_HOME)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (first) pageSwipe(-1)
            KeyEvent.KEYCODE_BUTTON_R1 -> if (first) pageSwipe(1)
            KeyEvent.KEYCODE_BUTTON_L2 -> precision = down
            KeyEvent.KEYCODE_BUTTON_START -> if (first) performGlobalAction(GLOBAL_ACTION_RECENTS)
            KeyEvent.KEYCODE_BUTTON_SELECT -> if (first) performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            KeyEvent.KEYCODE_BUTTON_THUMBR -> if (first) { px = screenW / 2f; py = screenH / 2f; moveCursorView() }
            KeyEvent.KEYCODE_DPAD_UP -> if (down) scroll(0f, -1f)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) scroll(0f, 1f)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) scroll(-1f, 0f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) scroll(1f, 0f)
            else -> return false // e.g. PS button: leave to the system
        }
        return true
    }

    // ---------------------------------------------------------------- gestures

    private fun gesture(path: Path, durationMs: Long) {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun tap() = gesture(Path().apply { moveTo(px, py) }, 40)

    private fun longPress() = gesture(Path().apply { moveTo(px, py) }, 700)

    /**
     * Scroll content in direction (dx, dy) like a mouse wheel: dy = 1 shows content further down,
     * which means the finger swipes up.
     */
    private fun scroll(dx: Float, dy: Float) {
        val dist = (min(screenW, screenH) * (0.15f + Prefs.scroll(prefs) / 100f * 0.35f))
        val cx = px.coerceIn(dist / 2 + 1, screenW - dist / 2 - 1)
        val cy = py.coerceIn(dist / 2 + 1, screenH - dist / 2 - 1)
        val path = Path().apply {
            moveTo(cx + dx * dist / 2, cy + dy * dist / 2)
            lineTo(cx - dx * dist / 2, cy - dy * dist / 2)
        }
        gesture(path, 220)
    }

    /** dir = 1: swipe to next page (finger right->left); -1: previous page. */
    private fun pageSwipe(dir: Int) {
        val y = py.coerceIn(1f, screenH - 2f)
        val path = Path().apply {
            moveTo(if (dir > 0) screenW * 0.85f else screenW * 0.15f, y)
            lineTo(if (dir > 0) screenW * 0.15f else screenW * 0.85f, y)
        }
        gesture(path, 250)
    }
}
