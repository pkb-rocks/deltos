package com.logseq.logseq

import android.content.Context
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Snapshot of Android's native physical keyboard and soft-IME signals.
 * Pure data so resolution logic can be verified directly in JVM unit tests.
 */
internal data class HardwareKeyboardSnapshot(
    val configHasQwerty: Boolean = false,
    val configHardKeyboardHidden: Boolean = true,
    val hasExternalAlphabeticKeyboard: Boolean = false,
    val softwareImeVisible: Boolean = false,
) {
    val activeConfigKeyboard: Boolean
        get() = configHasQwerty && !configHardKeyboardHidden

    val liveHardwareKeyboardConnected: Boolean
        get() = activeConfigKeyboard || hasExternalAlphabeticKeyboard
}

/**
 * Resolves whether the compact hardware-keyboard editing bar should be active.
 *
 * In [HardwareKeyboardBarMode.Auto], recent physical keyboard presence or hardware
 * key activity is latched so brief Bluetooth keyboard standby/sleep does not flap
 * back to the full touch bar until the software IME visibly takes over or the user
 * explicitly changes the setting.
 */
internal class HardwareKeyboardBarResolver(
    initialMode: HardwareKeyboardBarMode = HardwareKeyboardBarMode.Auto,
    initialSnapshot: HardwareKeyboardSnapshot = HardwareKeyboardSnapshot(),
) {
    var mode: HardwareKeyboardBarMode = initialMode
        private set

    var snapshot: HardwareKeyboardSnapshot = initialSnapshot
        private set

    var hardwareKeyboardLatched: Boolean = initialSnapshot.liveHardwareKeyboardConnected
        private set

    val isCompactEditorBar: Boolean
        get() = resolve()

    fun updateMode(nextMode: HardwareKeyboardBarMode): Boolean {
        if (mode != nextMode) {
            mode = nextMode
            // Re-anchor latch to the live state when the user explicitly changes the setting.
            hardwareKeyboardLatched = snapshot.liveHardwareKeyboardConnected
        }
        return resolve()
    }

    fun updateSnapshot(nextSnapshot: HardwareKeyboardSnapshot): Boolean {
        snapshot = nextSnapshot
        if (nextSnapshot.liveHardwareKeyboardConnected) {
            hardwareKeyboardLatched = true
        } else if (nextSnapshot.softwareImeVisible) {
            hardwareKeyboardLatched = false
        }
        return resolve()
    }

    fun recordHardwareKeyActivity(): Boolean {
        hardwareKeyboardLatched = true
        return resolve()
    }

    fun resolve(): Boolean = when (mode) {
        HardwareKeyboardBarMode.AlwaysCompact -> true
        HardwareKeyboardBarMode.AlwaysFull -> false
        HardwareKeyboardBarMode.Auto ->
            snapshot.liveHardwareKeyboardConnected || hardwareKeyboardLatched
    }
}

internal fun isExternalAlphabeticKeyboard(device: InputDevice?): Boolean {
    if (device == null || device.isVirtual) return false
    if (!device.isEnabled) return false
    val isKeyboard = (device.sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
    if (!isKeyboard || device.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        device.isExternal
    } else {
        device.id > 0
    }
}

internal fun hasExternalAlphabeticKeyboard(inputManager: InputManager?): Boolean {
    val ids = inputManager?.inputDeviceIds ?: return false
    return ids.any { id -> isExternalAlphabeticKeyboard(inputManager.getInputDevice(id)) }
}

internal fun readHardwareKeyboardSnapshot(
    context: Context,
    configuration: Configuration = context.resources.configuration,
    softwareImeVisible: Boolean = false,
): HardwareKeyboardSnapshot {
    val inputManager = context.getSystemService(InputManager::class.java)
    return HardwareKeyboardSnapshot(
        configHasQwerty = configuration.keyboard == Configuration.KEYBOARD_QWERTY,
        configHardKeyboardHidden = configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_YES,
        hasExternalAlphabeticKeyboard = hasExternalAlphabeticKeyboard(inputManager),
        softwareImeVisible = softwareImeVisible,
    )
}

internal fun isPhysicalHardwareKeyEvent(event: KeyEvent): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN) return false
    val deviceId = event.deviceId
    if (deviceId <= 0 || deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return false
    val device = event.device ?: return false
    if (device.isVirtual) return false
    val isKeyboard = (device.sources and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
    if (!isKeyboard || device.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) return false
    return when (event.keyCode) {
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_HEADSETHOOK -> false
        else -> true
    }
}
