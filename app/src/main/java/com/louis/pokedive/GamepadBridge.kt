package com.louis.pokedive

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Passerelle entre la manette Android (ex. manette intégrée de l'AYN Thor) et l'API Gamepad du site.
 *
 * Les événements natifs (touches + axes) sont lus ici, puis exposés au JavaScript via
 * `window.AndroidPad.state()`. Le script `gamepad-bridge.js` remplace `navigator.getGamepads()`
 * pour renvoyer une manette au format « standard » (même disposition qu'une manette Xbox dans Chrome).
 *
 * Indices du mapping standard W3C :
 *  0 A · 1 B · 2 X · 3 Y · 4 LB · 5 RB · 6 LT · 7 RT · 8 Select · 9 Start
 *  10 L3 · 11 R3 · 12 Haut · 13 Bas · 14 Gauche · 15 Droite · 16 Home
 * Axes : 0 LX · 1 LY · 2 RX · 3 RY
 */
class GamepadBridge(private val context: Context, private val onConnectionChanged: (Boolean) -> Unit) :
    InputManager.InputDeviceListener {

    private val inputManager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val buttons = FloatArray(17)
    private val axes = FloatArray(4)
    // Boutons tenus sous forme de touches (séparés des valeurs venues des axes : gâchettes, croix « hat »).
    private val keyButtons = BooleanArray(17)
    private val hatButtons = BooleanArray(17)
    private val axisTriggers = FloatArray(2)

    private var deviceId = -1
    private var realName = "Android Gamepad"
    private var realVendor = 0
    private var realProduct = 0
    private var deviceName = "Android Gamepad"
    private var timestamp = 0.0

    // Appuis virtuels (ex. touche Retour → bouton Start) : bouton → fin de l'appui (uptime ms).
    private val virtualUntil = LongArray(17)

    /** Style des libellés : "auto", "xbox", "ps", "nintendo". Le jeu le déduit du nom de la manette. */
    var style: String = "auto"
        @Synchronized set(v) { field = v; deviceName = buildName() }

    /** Interface « console » (libellés manette) plutôt qu'interface tactile. */
    @Volatile var padUiEnabled: Boolean = true

    private fun buildName(): String {
        val neutral = realName
            .replace(Regex("(?i)054c|playstation|dualshock|dualsense|wireless controller|057e|nintendo|pro controller|joy-con|switch"), "")
            .replace(';', ' ').replace(',', ' ').trim().ifEmpty { "Gamepad" }
        return when (style) {
            "xbox" -> "$neutral (STANDARD GAMEPAD Vendor: 045e Product: 028e)"
            "ps" -> "DualSense $neutral (STANDARD GAMEPAD Vendor: 054c Product: 0ce6)"
            "nintendo" -> "Nintendo $neutral (STANDARD GAMEPAD Vendor: 057e Product: 2009)"
            else -> realName.replace(';', ' ').replace(',', ' ') +
                " (STANDARD GAMEPAD Vendor: %04x Product: %04x)".format(realVendor, realProduct)
        }
    }

    /** Simule un appui bref sur un bouton du mapping standard (lu par le jeu à la frame suivante). */
    @Synchronized
    fun pulse(button: Int, durationMs: Long = 130) {
        if (button !in buttons.indices || deviceId == -1) return
        virtualUntil[button] = SystemClock.uptimeMillis() + durationMs
        timestamp = SystemClock.uptimeMillis().toDouble()
    }

    fun start() {
        inputManager.registerInputDeviceListener(this, mainHandler)
        pickDevice()
    }

    fun stop() {
        inputManager.unregisterInputDeviceListener(this)
    }

    val isConnected: Boolean
        @Synchronized get() = deviceId != -1

    // ---------- Détection de la manette ----------

    private fun isGamepad(dev: InputDevice?): Boolean {
        if (dev == null || dev.isVirtual) return false
        val s = dev.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    @Synchronized
    private fun pickDevice() {
        val was = deviceId != -1
        val stillThere = deviceId != -1 && isGamepad(InputDevice.getDevice(deviceId))
        if (!stillThere) {
            deviceId = -1
            for (id in InputDevice.getDeviceIds()) {
                val d = InputDevice.getDevice(id)
                if (isGamepad(d)) {
                    useDevice(d!!)
                    break
                }
            }
            if (deviceId == -1) resetState()
        }
        val now = deviceId != -1
        if (now != was) mainHandler.post { onConnectionChanged(now) }
    }

    private fun useDevice(d: InputDevice) {
        deviceId = d.id
        realName = d.name
        realVendor = d.vendorId
        realProduct = d.productId
        // Le site choisit les libellés (Xbox / PlayStation / Nintendo) d'après ce nom.
        deviceName = buildName()
        resetState()
    }

    private fun resetState() {
        buttons.fill(0f); axes.fill(0f); keyButtons.fill(false); hatButtons.fill(false); axisTriggers.fill(0f)
    }

    override fun onInputDeviceAdded(id: Int) = pickDevice()
    override fun onInputDeviceRemoved(id: Int) = pickDevice()
    override fun onInputDeviceChanged(id: Int) = pickDevice()

    // ---------- Touches ----------

    private fun keyToButton(code: Int): Int = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> 0
        KeyEvent.KEYCODE_BUTTON_B -> 1
        KeyEvent.KEYCODE_BUTTON_X -> 2
        KeyEvent.KEYCODE_BUTTON_Y -> 3
        KeyEvent.KEYCODE_BUTTON_L1 -> 4
        KeyEvent.KEYCODE_BUTTON_R1 -> 5
        KeyEvent.KEYCODE_BUTTON_L2 -> 6
        KeyEvent.KEYCODE_BUTTON_R2 -> 7
        KeyEvent.KEYCODE_BUTTON_SELECT -> 8
        KeyEvent.KEYCODE_BUTTON_START -> 9
        KeyEvent.KEYCODE_BUTTON_THUMBL -> 10
        KeyEvent.KEYCODE_BUTTON_THUMBR -> 11
        KeyEvent.KEYCODE_DPAD_UP -> 12
        KeyEvent.KEYCODE_DPAD_DOWN -> 13
        KeyEvent.KEYCODE_DPAD_LEFT -> 14
        KeyEvent.KEYCODE_DPAD_RIGHT -> 15
        KeyEvent.KEYCODE_BUTTON_MODE -> 16
        else -> -1
    }

    /** @return true si l'événement vient de la manette et a été consommé. */
    fun handleKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        // Retour, Home, volume… restent gérés par le système / l'activité.
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME ||
            code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN ||
            code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_POWER
        ) return false

        val dev = event.device
        val fromPad = isGamepad(dev) || KeyEvent.isGamepadButton(code)
        if (!fromPad) return false
        val idx = keyToButton(code)
        if (idx < 0) return KeyEvent.isGamepadButton(code) // bouton inconnu : on l'avale pour éviter un « Retour » parasite

        synchronized(this) {
            if (dev != null && dev.id != deviceId && isGamepad(dev)) {
                val was = deviceId != -1
                useDevice(dev)
                if (!was) mainHandler.post { onConnectionChanged(true) }
            }
            when (event.action) {
                KeyEvent.ACTION_DOWN -> keyButtons[idx] = true
                KeyEvent.ACTION_UP -> keyButtons[idx] = false
            }
            recompute()
        }
        return true
    }

    // ---------- Sticks, gâchettes, croix ----------

    private fun axis(e: MotionEvent, dev: InputDevice, a: Int): Float {
        val range = dev.getMotionRange(a, e.source) ?: return 0f
        val v = e.getAxisValue(a)
        return if (abs(v) > range.flat) v else 0f
    }

    private fun has(dev: InputDevice, a: Int) = dev.getMotionRange(a) != null

    fun handleMotion(e: MotionEvent): Boolean {
        val dev = e.device ?: return false
        if (!isGamepad(dev)) return false
        if ((e.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK &&
            (e.source and InputDevice.SOURCE_GAMEPAD) != InputDevice.SOURCE_GAMEPAD
        ) return false
        if (e.action != MotionEvent.ACTION_MOVE) return true

        synchronized(this) {
            if (dev.id != deviceId) {
                val was = deviceId != -1
                useDevice(dev)
                if (!was) mainHandler.post { onConnectionChanged(true) }
            }
            axes[0] = axis(e, dev, MotionEvent.AXIS_X)
            axes[1] = axis(e, dev, MotionEvent.AXIS_Y)

            // Stick droit : Z/RZ sur la plupart des manettes Android, RX/RY sur certaines.
            val rightOnZ = has(dev, MotionEvent.AXIS_Z) && has(dev, MotionEvent.AXIS_RZ)
            if (rightOnZ) {
                axes[2] = axis(e, dev, MotionEvent.AXIS_Z)
                axes[3] = axis(e, dev, MotionEvent.AXIS_RZ)
            } else {
                axes[2] = axis(e, dev, MotionEvent.AXIS_RX)
                axes[3] = axis(e, dev, MotionEvent.AXIS_RY)
            }

            // Gâchettes analogiques.
            var lt = max(axis(e, dev, MotionEvent.AXIS_LTRIGGER), axis(e, dev, MotionEvent.AXIS_BRAKE))
            var rt = max(axis(e, dev, MotionEvent.AXIS_RTRIGGER), axis(e, dev, MotionEvent.AXIS_GAS))
            if (!rightOnZ && has(dev, MotionEvent.AXIS_Z) && !has(dev, MotionEvent.AXIS_LTRIGGER)) {
                lt = max(lt, axis(e, dev, MotionEvent.AXIS_Z))
                rt = max(rt, axis(e, dev, MotionEvent.AXIS_RZ))
            }
            axisTriggers[0] = lt.coerceIn(0f, 1f)
            axisTriggers[1] = rt.coerceIn(0f, 1f)

            // Croix envoyée comme axes HAT.
            val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
            hatButtons[14] = hx < -0.5f
            hatButtons[15] = hx > 0.5f
            hatButtons[12] = hy < -0.5f
            hatButtons[13] = hy > 0.5f

            recompute()
        }
        return true
    }

    private fun recompute() {
        for (i in buttons.indices) buttons[i] = if (keyButtons[i] || hatButtons[i]) 1f else 0f
        buttons[6] = max(buttons[6], axisTriggers[0])
        buttons[7] = max(buttons[7], axisTriggers[1])
        timestamp = SystemClock.uptimeMillis().toDouble()
    }

    // ---------- API exposée au JavaScript ----------

    /** "1;nom;timestamp;b0,b1,…;a0,a1,a2,a3"  ou  "0" si aucune manette. */
    @JavascriptInterface
    @Synchronized
    fun state(): String {
        if (deviceId == -1) return "0"
        val now = SystemClock.uptimeMillis()
        val sb = StringBuilder(160)
        sb.append("1;").append(deviceName).append(';').append(timestamp.toLong()).append(';')
        for (i in buttons.indices) {
            if (i > 0) sb.append(',')
            sb.append(if (virtualUntil[i] > now) "1" else round3(buttons[i]))
        }
        sb.append(';')
        for (i in axes.indices) {
            if (i > 0) sb.append(',')
            sb.append(round3(axes[i]))
        }
        return sb.toString()
    }

    @JavascriptInterface
    fun padUi(): Boolean = padUiEnabled

    private fun round3(v: Float): String {
        val r = (v * 1000f).roundToInt()
        return if (r == 0) "0" else (r / 1000f).toString()
    }

    /** Vibration de la manette (vibrationActuator.playEffect côté web). */
    @JavascriptInterface
    fun rumble(durationMs: Int, strong: Double, weak: Double) {
        val vib = vibrator() ?: return
        val mag = max(strong, weak).coerceIn(0.0, 1.0)
        if (durationMs <= 0 || mag <= 0.0) {
            vib.cancel(); return
        }
        val amp = (mag * 255).roundToInt().coerceIn(1, 255)
        val dur = durationMs.coerceIn(1, 5000).toLong()
        try {
            if (vib.hasAmplitudeControl()) vib.vibrate(VibrationEffect.createOneShot(dur, amp))
            else vib.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun vibrator(): Vibrator? {
        val dev = synchronized(this) { if (deviceId != -1) InputDevice.getDevice(deviceId) else null }
        if (dev != null) {
            val v = if (Build.VERSION.SDK_INT >= 31) dev.vibratorManager.defaultVibrator else @Suppress("DEPRECATION") dev.vibrator
            if (v.hasVibrator()) return v
        }
        // Repli : moteur de vibration de la console elle-même.
        val sys = if (Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
        return if (sys.hasVibrator()) sys else null
    }
}
