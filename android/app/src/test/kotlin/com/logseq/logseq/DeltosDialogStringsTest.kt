package com.logseq.logseq

import com.logseq.logseq.ui.DeltosUiLanguage
import com.logseq.logseq.ui.germanEditorAppearanceStrings
import com.logseq.logseq.ui.localizeGraphFilesStatus
import com.logseq.logseq.ui.resolveDeltosUiLanguage
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DeltosDialogStringsTest {
    @Test fun germanEditorAppearanceStringsCoverHardwareKeyboardToolbarModes() {
        assertEquals("Werkzeugleiste", germanEditorAppearanceStrings.toolbarSection)
        assertEquals("Automatisch", germanEditorAppearanceStrings.hardwareKeyboardBarLabel(HardwareKeyboardBarMode.Auto))
        assertEquals("Immer kompakt", germanEditorAppearanceStrings.hardwareKeyboardBarLabel(HardwareKeyboardBarMode.AlwaysCompact))
        assertEquals("Immer vollständig", germanEditorAppearanceStrings.hardwareKeyboardBarLabel(HardwareKeyboardBarMode.AlwaysFull))
        assertTrue(germanEditorAppearanceStrings.toolbarHint.isNotBlank())
    }

    @Test fun explicitAppLanguageOverridesSystemAndTraditionalChineseDoesNotBecomeSimplified() {
        assertEquals(DeltosUiLanguage.De, resolveDeltosUiLanguage("de-AT", "en-US"))
        assertEquals(DeltosUiLanguage.ZhCn, resolveDeltosUiLanguage("zh_Hans_CN", "de-DE"))
        assertEquals(DeltosUiLanguage.De, resolveDeltosUiLanguage("system", "de-DE"))
        assertEquals(DeltosUiLanguage.En, resolveDeltosUiLanguage("fr", "de-DE"))
        for (locale in listOf("zh-TW", "zh-Hant", "zh-HK", "zh-MO")) {
            assertEquals(DeltosUiLanguage.En, resolveDeltosUiLanguage(locale, "zh-CN"))
        }
    }

    @Test fun localizedStatusesKeepDiagnosticDetailsAndNamesIntact() {
        val detail = "permission denied: /数据/α.md\nline 2 (device error)"
        val message = "Backup failed: $detail"
        for (language in listOf(DeltosUiLanguage.De, DeltosUiLanguage.ZhCn)) {
            val translated = localizeGraphFilesStatus(message, language)
            assertNotEquals(message, translated)
            assertTrue(translated.endsWith(detail))
            assertTrue(localizeGraphFilesStatus("Restored as Notiz 中文 (restored).", language).contains("Notiz 中文 (restored)"))
            assertTrue(localizeGraphFilesStatus("Local history saved (a1b2c3d4).", language).contains("a1b2c3d4"))
            assertEquals("Unknown error: $detail", localizeGraphFilesStatus("Unknown error: $detail", language))
        }
        assertEquals(message, localizeGraphFilesStatus(message, DeltosUiLanguage.En))
    }

    @Test fun typingRedrawThrottleStringsAreLocalizedForDeEnAndZhCn() {
        assertTrue(germanEditorAppearanceStrings.typingThrottleSection.isNotBlank())
        assertTrue(germanEditorAppearanceStrings.typingThrottleShortLabel.isNotBlank())
        assertTrue(germanEditorAppearanceStrings.typingThrottleHint.isNotBlank())
        assertEquals("Aus", germanEditorAppearanceStrings.typingThrottleLabel(TypingRedrawThrottle.Off))
        assertEquals("120 ms", germanEditorAppearanceStrings.typingThrottleLabel(TypingRedrawThrottle.Ms120))
        assertEquals("180 ms", germanEditorAppearanceStrings.typingThrottleLabel(TypingRedrawThrottle.Ms180))
        assertEquals("250 ms", germanEditorAppearanceStrings.typingThrottleLabel(TypingRedrawThrottle.Ms250))

        val requiredKeys = listOf(
            "editor_typing_throttle",
            "editor_typing_throttle_short",
            "editor_typing_throttle_off",
            "editor_typing_throttle_ms",
            "editor_typing_throttle_hint",
        )
        val enXml = File("src/main/res/values/editor_appearance.xml").readText()
        val zhXml = File("src/main/res/values-zh-rCN/editor_appearance.xml").readText()
        for (key in requiredKeys) {
            assertTrue("EN resource missing $key", enXml.contains("name=\"$key\""))
            assertTrue("zh-CN resource missing $key", zhXml.contains("name=\"$key\""))
        }
        assertNotEquals(enXml, zhXml)
    }
}
