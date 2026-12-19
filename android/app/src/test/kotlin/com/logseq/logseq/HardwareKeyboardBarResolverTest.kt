package com.logseq.logseq

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareKeyboardBarResolverTest {
    @Test fun modeFromIdResolvesKnownIdsAndFallsBackToAuto() {
        assertEquals(HardwareKeyboardBarMode.Auto, HardwareKeyboardBarMode.fromId("auto"))
        assertEquals(HardwareKeyboardBarMode.AlwaysCompact, HardwareKeyboardBarMode.fromId("compact"))
        assertEquals(HardwareKeyboardBarMode.AlwaysFull, HardwareKeyboardBarMode.fromId("full"))
        assertEquals(HardwareKeyboardBarMode.Auto, HardwareKeyboardBarMode.fromId(null))
        assertEquals(HardwareKeyboardBarMode.Auto, HardwareKeyboardBarMode.fromId("unknown-mode"))
    }

    @Test fun explicitModesOverrideHardwareAndImeSignals() {
        val touchOnly = HardwareKeyboardSnapshot(
            configHasQwerty = false,
            configHardKeyboardHidden = true,
            hasExternalAlphabeticKeyboard = false,
            softwareImeVisible = true,
        )
        val connected = HardwareKeyboardSnapshot(
            configHasQwerty = true,
            configHardKeyboardHidden = false,
            hasExternalAlphabeticKeyboard = true,
            softwareImeVisible = false,
        )

        val compactResolver = HardwareKeyboardBarResolver(HardwareKeyboardBarMode.AlwaysCompact, touchOnly)
        assertTrue(compactResolver.isCompactEditorBar)
        assertTrue(compactResolver.updateSnapshot(touchOnly))

        val fullResolver = HardwareKeyboardBarResolver(HardwareKeyboardBarMode.AlwaysFull, connected)
        assertFalse(fullResolver.isCompactEditorBar)
        assertFalse(fullResolver.recordHardwareKeyActivity())
        assertFalse(fullResolver.updateSnapshot(connected))
    }

    @Test fun autoModeDetectsConfigQwertyAndExternalAlphabeticKeyboard() {
        val resolver = HardwareKeyboardBarResolver(HardwareKeyboardBarMode.Auto)
        assertFalse(resolver.isCompactEditorBar)

        // Hidden QWERTY config does not activate compact mode.
        assertFalse(resolver.updateSnapshot(HardwareKeyboardSnapshot(
            configHasQwerty = true,
            configHardKeyboardHidden = true,
            hasExternalAlphabeticKeyboard = false,
        )))

        // Active QWERTY config activates compact mode.
        assertTrue(resolver.updateSnapshot(HardwareKeyboardSnapshot(
            configHasQwerty = true,
            configHardKeyboardHidden = false,
            hasExternalAlphabeticKeyboard = false,
        )))

        // Separate resolver: external alphabetic keyboard activates even when configHasQwerty is false.
        val externalResolver = HardwareKeyboardBarResolver(HardwareKeyboardBarMode.Auto)
        assertTrue(externalResolver.updateSnapshot(HardwareKeyboardSnapshot(
            configHasQwerty = false,
            configHardKeyboardHidden = true,
            hasExternalAlphabeticKeyboard = true,
        )))
    }

    @Test fun autoModeLatchesAcrossBluetoothStandbyUntilSoftwareImeTakesOver() {
        val resolver = HardwareKeyboardBarResolver(
            initialMode = HardwareKeyboardBarMode.Auto,
            initialSnapshot = HardwareKeyboardSnapshot(hasExternalAlphabeticKeyboard = true),
        )
        assertTrue(resolver.isCompactEditorBar)
        assertTrue(resolver.hardwareKeyboardLatched)

        // Bluetooth keyboard enters standby: external device disappears, soft IME is NOT shown.
        assertTrue(resolver.updateSnapshot(HardwareKeyboardSnapshot(
            hasExternalAlphabeticKeyboard = false,
            softwareImeVisible = false,
        )))
        assertTrue("Latch prevents flapping during BT standby", resolver.hardwareKeyboardLatched)

        // User wakes BT keyboard with a keypress: stays compact.
        assertTrue(resolver.recordHardwareKeyActivity())

        // User powers off BT keyboard and taps to edit: software IME visibly takes over.
        assertFalse(resolver.updateSnapshot(HardwareKeyboardSnapshot(
            hasExternalAlphabeticKeyboard = false,
            softwareImeVisible = true,
        )))
        assertFalse("Soft IME takeover clears latch", resolver.hardwareKeyboardLatched)

        // Dismissing soft IME stays in full touch mode until a hardware keyboard returns.
        assertFalse(resolver.updateSnapshot(HardwareKeyboardSnapshot(
            hasExternalAlphabeticKeyboard = false,
            softwareImeVisible = false,
        )))
    }

    @Test fun hardwareKeyActivityLatchesCompactModeAndExplicitModeChangeReanchorsLatch() {
        val resolver = HardwareKeyboardBarResolver(HardwareKeyboardBarMode.Auto)
        assertFalse(resolver.isCompactEditorBar)

        // A physical keypress latches compact mode even before InputManager updates.
        assertTrue(resolver.recordHardwareKeyActivity())
        assertTrue(resolver.hardwareKeyboardLatched)

        // Explicitly changing mode to AlwaysFull and back to Auto re-anchors latch to live state (false).
        assertFalse(resolver.updateMode(HardwareKeyboardBarMode.AlwaysFull))
        assertFalse(resolver.hardwareKeyboardLatched)
        assertFalse(resolver.updateMode(HardwareKeyboardBarMode.Auto))
    }

    @Test fun preferencesPersistHardwareKeyboardBarModeAndSafelyFallback() {
        val backing = InMemorySharedPreferences()
        val initial = EditorAppearancePreferences(backing)
        assertEquals(HardwareKeyboardBarMode.Auto, initial.value.hardwareKeyboardBarMode)

        initial.update(initial.value.copy(hardwareKeyboardBarMode = HardwareKeyboardBarMode.AlwaysCompact))
        assertEquals("compact", backing.getString("hardwareKeyboardBarMode", null))

        val reloaded = EditorAppearancePreferences(backing)
        assertEquals(HardwareKeyboardBarMode.AlwaysCompact, reloaded.value.hardwareKeyboardBarMode)

        reloaded.update(reloaded.value.copy(hardwareKeyboardBarMode = HardwareKeyboardBarMode.AlwaysFull))
        assertEquals(HardwareKeyboardBarMode.AlwaysFull, EditorAppearancePreferences(backing).value.hardwareKeyboardBarMode)

        // Corrupted or future id falls back safely to Auto.
        backing.edit().putString("hardwareKeyboardBarMode", "future-mode").apply()
        assertEquals(HardwareKeyboardBarMode.Auto, EditorAppearancePreferences(backing).value.hardwareKeyboardBarMode)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) data.clear()
                for ((k, v) in pending) {
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
