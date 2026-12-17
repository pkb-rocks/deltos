package com.logseq.logseq

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent as AndroidKeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.logseq.logseq.ui.extensions.logseqExtensionRegistry
import dev.lui.LuiBackend
import dev.lui.LuiEvent
import kotlinx.coroutines.awaitCancellation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class AndroidEditorKeyboardTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val events = mutableListOf<LuiEvent>()
    private lateinit var backend: LuiBackend
    private var generation = 1

    @Before fun isolateSystemInputMethod() {
        ui.activityRule.scenario.onActivity { activity ->
            // These tests drive the editor's input connection directly. A system IME can send
            // asynchronous composition updates to the same field between test commands.
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
    }

    private fun render(title: String, inputPolicy: String = "{}",
        appearance: EditorAppearance = EditorAppearance(),
        importPastedImage: (suspend (Uri) -> JSONObject)? = null): SemanticsNodeInteraction {
        val registry = logseqExtensionRegistry(importPastedImage = importPastedImage)
        backend = LuiBackend(onEvent = { events.add(it) }, extensions = registry)
        val ops = JSONArray().put(JSONObject().put("op", "create-node").put("id", 1).put("kind", "root"))
            .put(JSONObject().put("op", "create-extension").put("id", 2).put("identifier", "outliner-editor")
                .put("fingerprint", registry.registration("outliner-editor")!!.fingerprint))
            .put(JSONObject().put("op", "insert-child").put("parent", 1).put("child", 2).put("index", 0))
        mapOf("block-id" to "keyboard-block", "title" to title, "caret-utf16-offset" to title.length,
            "selection-revision" to 0, "focus-enabled" to true, "completion-active" to false, "input-policy" to inputPolicy).forEach { (name, value) ->
            ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2).put("property", name).put("value", value))
        }
        val applied = backend.applyJson(JSONObject().put("generation", 1).put("ops", ops).toString())
        assertTrue(backend.lastError, applied)
        ui.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalEditorAppearance provides appearance) {
                    backend.Content(1)
                }
            }
        }
        return ui.onNodeWithTag("field.outliner.block.keyboard-block").assertIsFocused()
    }

    private fun renderDocument(): SemanticsNodeInteraction {
        val registry = logseqExtensionRegistry()
        backend = LuiBackend(onEvent = { events.add(it) }, extensions = registry)
        val ops = JSONArray().put(JSONObject().put("op", "create-node").put("id", 1).put("kind", "root"))
        fun child(id: Int, name: String, props: Map<String, Any>) {
            ops.put(JSONObject().put("op", "create-extension").put("id", id).put("identifier", name)
                .put("fingerprint", registry.registration(name)!!.fingerprint))
            // Each extension accepts standard content, as in the actual outline tree.
            val parent = if (id == 2) 1 else {
                val container = id + 10
                ops.put(JSONObject().put("op", "create-node").put("id", container).put("kind", "box"))
                ops.put(JSONObject().put("op", "insert-child").put("parent", id - 1).put("child", container).put("index", 0))
                container
            }
            ops.put(JSONObject().put("op", "insert-child").put("parent", parent).put("child", id).put("index", 0))
            props.forEach { (key, value) ->
                ops.put(JSONObject().put("op", "set-extension-prop").put("id", id).put("property", key).put("value", value))
            }
        }
        child(2, "outliner-blank-space", mapOf("edges" to "[]", "selected" to false, "document" to ""))
        child(3, "outliner-blank-row", mapOf("block-id" to "b"))
        child(4, "outliner-editor", mapOf("block-id" to "b", "title" to "One\nTwo",
            "selection-revision" to 0, "focus-enabled" to true, "completion-active" to false,
            "input-policy" to "{}", "caret-utf16-offset" to 5))
        val applied = backend.applyJson(JSONObject().put("generation", 1).put("ops", ops).toString())
        assertTrue(backend.lastError, applied)
        ui.setContent { MaterialExpressiveTheme { backend.Content(1) } }
        return ui.onNodeWithTag("field.outliner.block.b").assertIsFocused()
    }

    @Test fun upLandsOnLastLineAndRetainsColumnWhileTyping() {
        val editor = renderDocument()
        editor.performTextInputSelection(TextRange(1))
        editor.performKeyInput { pressKey(Key.DirectionUp) }
        editor.performTextInput("X")
        acknowledge("previous", "abc\ndef", 1, 1, node = 4)
        ui.onNodeWithTag("field.outliner.block.previous").assertIsFocused().assertTextEquals("abc\ndXef")
    }

    @Test fun arrowThenTypingSurvivesDelayedNavigation() {
        val editor = renderDocument()
        editor.performKeyInput { pressKey(Key.DirectionDown) }
        editor.performTextInput("ß")
        acknowledge("next", "ABC", 1, 1, node = 4)
        ui.onNodeWithTag("field.outliner.block.next").assertIsFocused().assertTextEquals("AßBC")
        ui.waitUntil(3_000) {
            events.filterIsInstance<LuiEvent.Extension>().any { it.name == "text-change" && it.values["title"] == "AßBC" }
        }
    }

    @Test fun arrowDuringReturnWaitsForItsNewBlock() {
        val editor = renderDocument()
        editor.performKeyInput { pressKey(Key.Enter); pressKey(Key.DirectionDown) }
        ui.runOnIdle { assertTrue(events.filterIsInstance<LuiEvent.Extension>().none { it.name == "keyboard" }) }
        acknowledge("split", "wo", 0, 1, node = 4)
        ui.runOnIdle { assertTrue(events.filterIsInstance<LuiEvent.Extension>().any {
            it.name == "keyboard" && JSONObject(it.values["value"] as String).getString("command") == "down"
        }) }
        acknowledge("following", "Next", 0, 2, node = 4)
        ui.onNodeWithTag("field.outliner.block.following").assertIsFocused().assertTextEquals("Next")
    }

    @Test fun layoutEdgesDelegateToTheDocumentButInnerLinesStayInTheField() {
        val editor = renderDocument()
        fun commands() = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "keyboard" }
            .map { JSONObject(it.values["value"] as String).getString("command") }
        editor.performKeyInput { pressKey(Key.DirectionUp) }
        editor.assertIsFocused()
        ui.runOnIdle { assertTrue(commands().isEmpty()) }
        editor.performTextInputSelection(TextRange(0))
        editor.performKeyInput { pressKey(Key.DirectionUp) }
        acknowledge("b", "One\nTwo", 0, 1, node = 4)
        editor.performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.DirectionUp); keyUp(Key.ShiftLeft) }
        editor.performKeyInput { pressKey(Key.DirectionLeft) }
        editor.assertIsFocused()
        ui.runOnIdle { assertEquals(listOf("up", "extendUp", "left"), commands()) }
    }

    private fun waitForClipboardImage(file: File) {
        val clipboard = ui.activity.getSystemService(ClipboardManager::class.java)
        try {
            ui.waitUntil("the copied image to be readable from the clipboard", 5_000) {
                ui.runOnUiThread {
                    val clip = clipboard.primaryClip
                    clip != null && clip.itemCount == 1 && clip.getItemAt(0).uri?.lastPathSegment == file.name
                }
            }
        } catch (timeout: ComposeTimeoutException) {
            val focus = runCatching {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                val descriptor = automation.executeShellCommand("dumpsys -t 3 window displays")
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { reader ->
                    reader.lineSequence().map(String::trim)
                        .filter { it.startsWith("mCurrentFocus=") || it.startsWith("mFocusedApp=") }
                        .joinToString(", ")
                        .ifEmpty { "WindowManager reported no focused window" }
                }
            }.getOrDefault("WindowManager focus snapshot unavailable")
            throw AssertionError("The copied image was unavailable from the clipboard ($focus)", timeout)
        }
    }

    @Test fun pasteFromImageClipboardHandsTheEditorAnAsset() {
        val file = File.createTempFile("image-paste", ".png", ui.activity.cacheDir)
        val image = Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888)
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        try {
            val editor = render("") { uri ->
                val bytes = ui.activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                assertArrayEquals(file.readBytes(), bytes)
                JSONObject().put("localPath", file.path).put("assetType", "png")
            }
            ui.runOnIdle {
                val platform = AndroidPlatformServices(ui.activity)
                platform.copyImages(listOf(file.path), replacing = platform.clipboardTimestamp())
            }
            waitForClipboardImage(file)
            editor.performKeyInput {
                keyDown(Key.CtrlLeft)
                pressKey(Key.V)
                keyUp(Key.CtrlLeft)
            }
            ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any { it.name == "paste-content" } }
            ui.runOnIdle {
                val event = events.filterIsInstance<LuiEvent.Extension>().single { it.name == "paste-content" }
                val payload = JSONObject(event.values["value"] as String)
                assertEquals("", payload.getString("beforeTitle"))
                assertEquals("png", payload.getJSONArray("assets").getJSONObject(0).getString("assetType"))
            }
        } finally {
            file.delete()
        }
    }

    private fun acknowledge(block: String, title: String, caret: Int, selectionRevision: Int? = null, node: Int = 2) {
        ui.runOnIdle {
            val ops = JSONArray()
            buildMap {
                put("block-id", block)
                put("title", title)
                put("caret-utf16-offset", caret)
                selectionRevision?.let { put("selection-revision", it) }
            }.forEach { (name, value) ->
                ops.put(JSONObject().put("op", "set-extension-prop").put("id", node).put("property", name).put("value", value))
            }
            assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
        }
    }

    @Test fun blockEditorCannotTakeInputWhilePickerOwnsFocus() {
        val editor = render("Before")
        ui.runOnIdle {
            val ops = JSONArray().put(JSONObject().put("op", "set-extension-prop").put("id", 2)
                .put("property", "focus-enabled").put("value", false))
            assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
        }
        editor.performTouchInput { click() }
        editor.assert(!isFocused()).assertIsNotEnabled()
    }

    @Test fun codeEditingHighlightsDefinitionsAndPreservesSelectionAndInput() {
        val source = "(def answer 42)\n(defn square [x] (* x x))"
        val field = render(source, """{"multiline":true,"code":true,"language":"clojure"}""")
        fun layout(): androidx.compose.ui.text.TextLayoutResult {
            val values = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            field.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(values) }
            return values.single()
        }
        ui.waitUntil(5_000) { layout().layoutInput.text.spanStyles.isNotEmpty() }
        assertEquals(source, layout().layoutInput.text.text)
        field.performTextInputSelection(TextRange(5, 11))
        field.performTextInput("value")
        ui.waitUntil(5_000) { layout().layoutInput.text.text.contains("(def value 42)") }
        assertTrue(layout().layoutInput.text.spanStyles.any { it.start == 1 && it.end == 4 })
    }

    @Test fun splitKeepsTextUntilTheEditorMovesToTheNewBlock() {
        val editor = render("Hello 中文 📝")
        editor.performTextInputSelection(TextRange(6))
        editor.performKeyInput { pressKey(Key.Enter) }
        acknowledge("keyboard-block", "Hello ", 6)
        editor.assertTextEquals("Hello 中文 📝")
        editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(6)))
        acknowledge("next-block", "中文 📝", 0)
        ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("中文 📝")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0)))
    }

    @Test fun typingDuringSplitIsMergedAtTheNewCaretAndPublishedForTheNewBlock() {
        val editor = render("Hello 中文 📝")
        editor.performTextInputSelection(TextRange(6))
        editor.performKeyInput { pressKey(Key.Enter) }
        editor.performTextInput("新📝")
        editor.assertTextEquals("Hello 中文 📝")
        acknowledge("keyboard-block", "Hello ", 6)
        acknowledge("next-block", "中文 📝", 0)
        acknowledge("next-block", "中文 📝", 0, selectionRevision = 1)
        ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("新📝中文 📝")
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any {
            it.name == "text-change" && it.values["title"] == "新📝中文 📝"
        } }
    }

    @Test fun rapidEnterAndUnicodeTypingKeepTheirOrderAcrossTwoHandoffs() {
        val editor = render("Tail")
        editor.performTextInputSelection(TextRange(0))
        pressHardwareEnterWithoutComposition()
        editor.performTextInput("first")
        pressHardwareEnterWithoutComposition()
        editor.performTextInput("后📝")
        acknowledge("next-one", "Tail", 0)
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" } >= 2 }
        ui.runOnIdle {
            val returns = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "return" }
            assertEquals("firstTail", returns.last().values["title"])
            assertEquals(5, returns.last().values["caret-utf16-offset"])
        }
        acknowledge("next-two", "Tail", 0)
        ui.onNodeWithTag("field.outliner.block.next-two").assertIsFocused().assertTextEquals("后📝Tail")
    }

    @Test fun repeatedEnterDuringHandoffIsNeverDebouncedIntoATextChange() {
        render("Draft")
        repeat(3) { pressHardwareEnterWithoutComposition() }
        acknowledge("second", "", 0)
        acknowledge("third", "", 0)
        ui.runOnIdle { assertEquals(3, events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" }) }
    }

    @Test fun splitAppliesTheNewEditorTextAndIdentityInOneFrame() {
        val editor = render("Original text")
        editor.performTextInputSelection(TextRange(0))
        editor.performKeyInput { pressKey(Key.Enter) }
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread {
                val ops = JSONArray()
                mapOf("block-id" to "next-block", "title" to "Retained text", "caret-utf16-offset" to 0).forEach { (name, value) ->
                    ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2).put("property", name).put("value", value))
                }
                assertTrue(backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
            }
            ui.mainClock.advanceTimeByFrame()
            ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("Retained text")
        } finally { ui.mainClock.autoAdvance = true }
    }

    // deltos#5: the core no longer echoes reported text, and publishing a keystroke
    // after the debounce must not redraw the editor on its own.
    @Test fun publishingTypedTextDoesNotRedrawTheEditor() {
        val editor = render("Draft")
        editor.performTextInputSelection(TextRange(5))
        var draws = 0
        val listener = android.view.ViewTreeObserver.OnDrawListener { draws++ }
        ui.activityRule.scenario.onActivity { it.window.decorView.viewTreeObserver.addOnDrawListener(listener) }
        try {
            editor.performTextInput("x")
            ui.waitForIdle()
            val afterKey = draws
            ui.mainClock.advanceTimeBy(500)
            ui.waitUntil(2_000) { events.filterIsInstance<LuiEvent.Extension>().any { it.name == "text-change" && it.values["title"] == "Draftx" } }
            ui.waitForIdle()
            editor.assertTextEquals("Draftx")
            assertEquals("publishing the keystroke must not draw again", afterKey, draws)
        } finally {
            ui.activityRule.scenario.onActivity { it.window.decorView.viewTreeObserver.removeOnDrawListener(listener) }
        }
    }

    // deltos#12: coalescing rapid typing bursts reduces editor draws on e-paper without dropping characters
    // and keeps virtual IME reads consistent while characters are buffered.
    @Test fun typingThrottleCoalescesRapidBurstIntoFewerDrawsWhilePreservingText() {
        val registry = logseqExtensionRegistry()
        backend = LuiBackend(onEvent = { events.add(it) }, extensions = registry)
        val ops = JSONArray().put(JSONObject().put("op", "create-node").put("id", 1).put("kind", "root"))
            .put(JSONObject().put("op", "create-extension").put("id", 2).put("identifier", "outliner-editor")
                .put("fingerprint", registry.registration("outliner-editor")!!.fingerprint))
            .put(JSONObject().put("op", "insert-child").put("parent", 1).put("child", 2).put("index", 0))
        mapOf("block-id" to "throttle-block", "title" to "", "caret-utf16-offset" to 0,
            "selection-revision" to 0, "focus-enabled" to true, "completion-active" to false, "input-policy" to "{}").forEach { (name, value) ->
            ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2).put("property", name).put("value", value))
        }
        assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", 1).put("ops", ops).toString()))

        var appearance by mutableStateOf(EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Off))
        ui.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalEditorAppearance provides appearance) {
                    backend.Content(1)
                }
            }
        }
        val editor = ui.onNodeWithTag("field.outliner.block.throttle-block").assertIsFocused()
        val burst = listOf("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "📝", "k")
        val expectedBurst = burst.joinToString("")

        fun measureBurstDraws(targetEditor: SemanticsNodeInteraction, checkVirtualRead: Boolean): Int {
            var draws = 0
            val listener = android.view.ViewTreeObserver.OnDrawListener { draws++ }
            val connection = inputConnection()
            ui.activityRule.scenario.onActivity { it.window.decorView.viewTreeObserver.addOnDrawListener(listener) }
            try {
                for ((index, token) in burst.withIndex()) {
                    ui.runOnIdle {
                        assertTrue(connection.commitText(token, 1))
                        if (checkVirtualRead && index == 3) {
                            assertEquals("abcd", connection.getTextBeforeCursor(10, 0)?.toString())
                            assertNull(connection.getSelectedText(0))
                            assertEquals(
                                "abcd",
                                connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.text?.toString(),
                            )
                            if (Build.VERSION.SDK_INT >= 31) {
                                val surrounding = connection.getSurroundingText(10, 10, 0)
                                assertEquals("abcd", surrounding?.text?.toString())
                                assertEquals(4, surrounding?.selectionStart)
                                assertEquals(4, surrounding?.selectionEnd)
                            }
                        }
                    }
                    ui.waitForIdle()
                }
                ui.waitUntil(3_000) {
                    val text = targetEditor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
                    text.endsWith(expectedBurst)
                }
                ui.waitForIdle()
                return draws
            } finally {
                ui.activityRule.scenario.onActivity { it.window.decorView.viewTreeObserver.removeOnDrawListener(listener) }
            }
        }

        val drawsOff = measureBurstDraws(editor, checkVirtualRead = false)
        editor.assertTextEquals(expectedBurst)

        acknowledge("throttle-block-2", "", 0, selectionRevision = 1)
        ui.runOnIdle { appearance = appearance.copy(typingRedrawThrottle = TypingRedrawThrottle.Ms250) }
        ui.waitForIdle()
        val throttledEditor = ui.onNodeWithTag("field.outliner.block.throttle-block-2").assertIsFocused()

        val drawsThrottled = measureBurstDraws(throttledEditor, checkVirtualRead = true)
        throttledEditor.assertTextEquals(expectedBurst)
        assertTrue(
            "Throttled burst should trigger fewer editor draws than Off (throttled=$drawsThrottled, off=$drawsOff)",
            drawsThrottled < drawsOff,
        )
    }

    @Test fun typingThrottleFlushesSynchronouslyBeforeBackspaceTriggerAndEnter() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        // Leading char commits immediately, subsequent chars buffer, then Backspace flushes and deletes the last buffered char.
        ui.runOnIdle {
            assertTrue(connection.commitText("a", 1))
            assertTrue(connection.commitText("b", 1))
            assertTrue(connection.commitText("c", 1))
            assertEquals("abc", connection.getTextBeforeCursor(10, 0)?.toString())
            assertTrue(connection.deleteSurroundingText(1, 0))
        }
        editor.assertTextEquals("ab")

        // Autocomplete trigger '/' flushes buffered characters and commits immediately.
        ui.runOnIdle {
            assertTrue(connection.commitText("x", 1))
            assertTrue(connection.commitText("y", 1))
            assertTrue(connection.commitText("/", 1))
        }
        editor.assertTextEquals("abxy/")

        // Enter (newline commit) flushes buffered characters before splitting the block.
        ui.runOnIdle {
            assertTrue(connection.commitText("1", 1))
            assertTrue(connection.commitText("2", 1))
            assertTrue(connection.commitText("\n", 1))
        }
        assertSplit("abxy/12")
    }

    @Test fun typingThrottleVirtualReadsAndCursorCapsModeDoNotFlushBufferedText() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        ui.runOnIdle {
            assertTrue(connection.commitText("H", 1))
            assertTrue(connection.commitText("i", 1))
            assertTrue(connection.commitText(".", 1))
            assertTrue(connection.commitText(" ", 1))
        }
        // Physical field must still hold only the leading character before virtual reads.
        assertEquals("H", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        var virtualSentenceCaps = -1
        var virtualCharCaps = -1
        ui.runOnIdle {
            assertEquals("Hi. ", connection.getTextBeforeCursor(10, 0)?.toString())
            assertNull(connection.getSelectedText(0))
            val extracted = connection.getExtractedText(ExtractedTextRequest(), 0)
            assertEquals("Hi. ", extracted?.text?.toString())
            assertEquals(4, extracted?.selectionStart)
            assertEquals(4, extracted?.selectionEnd)
            if (Build.VERSION.SDK_INT >= 31) {
                val surrounding = connection.getSurroundingText(10, 10, 0)
                assertEquals("Hi. ", surrounding?.text?.toString())
                assertEquals(4, surrounding?.selectionStart)
                assertEquals(4, surrounding?.selectionEnd)
            }
            virtualSentenceCaps = connection.getCursorCapsMode(TextUtils.CAP_MODE_SENTENCES)
            virtualCharCaps = connection.getCursorCapsMode(TextUtils.CAP_MODE_CHARACTERS)
            assertEquals(TextUtils.CAP_MODE_SENTENCES, virtualSentenceCaps)
            assertEquals(TextUtils.CAP_MODE_CHARACTERS, virtualCharCaps)
        }
        // None of the virtual IME reads may flush the buffered characters.
        assertEquals("H", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        ui.waitUntil(3_000) { editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "Hi. " }
        editor.assertTextEquals("Hi. ")

        // Virtual and flushed getCursorCapsMode must match Compose's underlying InputConnection exactly.
        ui.runOnIdle {
            assertEquals(virtualSentenceCaps, connection.getCursorCapsMode(TextUtils.CAP_MODE_SENTENCES))
            assertEquals(virtualCharCaps, connection.getCursorCapsMode(TextUtils.CAP_MODE_CHARACTERS))
        }
    }

    @Test fun typingThrottleTouchTapBeforeCommittedTextFlushesAndPlacesCaretAtStart() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()
        ui.runOnIdle {
            assertTrue(connection.commitText("a", 1))
            assertTrue(connection.commitText("b", 1))
        }
        assertEquals("a", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        // Tap at the leading edge before 'a': PointerEventPass.Initial flushes "b" first so text is "ab" and caret lands at 0.
        editor.performTouchInput { click(Offset(1f, centerY)) }
        ui.waitForIdle()
        editor.assertTextEquals("ab")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0)))
    }

    @Test fun typingThrottleSemanticsSetSelectionPreservesBufferedTextAndSelection() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        // Collapsed accessibility SetSelection(0, 0) while "b" is buffered after "a".
        ui.runOnIdle {
            assertTrue(connection.commitText("a", 1))
            assertTrue(connection.commitText("b", 1))
        }
        assertEquals("a", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        editor.performTextInputSelection(TextRange(0))
        ui.waitForIdle()
        editor.assertTextEquals("ab")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0)))

        // Non-collapsed accessibility SetSelection(0, 1) selecting "a" while "b" is buffered after "a".
        acknowledge("selection-range-block", "", 0, selectionRevision = 1)
        val rangeEditor = ui.onNodeWithTag("field.outliner.block.selection-range-block").assertIsFocused()
        val rangeConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(rangeConnection.commitText("a", 1))
            assertTrue(rangeConnection.commitText("b", 1))
        }
        assertEquals("a", rangeEditor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        rangeEditor.performTextInputSelection(TextRange(0, 1))
        ui.waitForIdle()
        rangeEditor.assertTextEquals("ab")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 1)))
    }

    @Test fun typingThrottleSemanticsSetSelectionAtAnchorFlushesAndKeepsCaretAtAnchor() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        ui.runOnIdle {
            assertTrue(connection.commitText("a", 1))
            assertTrue(connection.commitText("b", 1))
        }
        assertEquals("a", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        // Accessibility SetSelection(1, 1) right at the anchor must flush "b" synchronously, keep caret at 1,
        // and cause the next character 'c' to insert before 'b' ("acb", caret 2).
        editor.performTextInputSelection(TextRange(1))
        ui.waitForIdle()
        editor.assertTextEquals("ab")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(1)))

        ui.runOnIdle { assertTrue(connection.commitText("c", 1)) }
        ui.waitForIdle()
        ui.waitUntil(3_000) { editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "acb" }
        editor.assertTextEquals("acb")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2)))
    }

    @Test fun typingThrottleSemanticsSelectionOpensSelectionToolbar() {
        val registry = logseqExtensionRegistry()
        backend = LuiBackend(onEvent = { events.add(it) }, extensions = registry)
        val ops = JSONArray().put(JSONObject().put("op", "create-node").put("id", 1).put("kind", "root"))
            .put(JSONObject().put("op", "create-extension").put("id", 2).put("identifier", "outliner-editor")
                .put("fingerprint", registry.registration("outliner-editor")!!.fingerprint))
            .put(JSONObject().put("op", "insert-child").put("parent", 1).put("child", 2).put("index", 0))
        mapOf("block-id" to "keyboard-block", "title" to "hello world", "caret-utf16-offset" to 11,
            "selection-revision" to 0, "focus-enabled" to true, "completion-active" to false, "input-policy" to "{}").forEach { (name, value) ->
            ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2).put("property", name).put("value", value))
        }
        assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", 1).put("ops", ops).toString()))

        val toolbarShows = AtomicInteger(0)
        val trackingContextMenuProvider = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                toolbarShows.incrementAndGet()
                awaitCancellation()
            }
        }
        val trackingToolbar = object : TextToolbar {
            override var status: TextToolbarStatus = TextToolbarStatus.Hidden
            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) {
                status = TextToolbarStatus.Shown
                toolbarShows.incrementAndGet()
            }

            override fun hide() {
                status = TextToolbarStatus.Hidden
            }
        }
        ui.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalEditorAppearance provides EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250),
                    LocalTextContextMenuToolbarProvider provides trackingContextMenuProvider,
                    LocalTextToolbar provides trackingToolbar,
                ) {
                    backend.Content(1)
                }
            }
        }

        val editor = ui.onNodeWithTag("field.outliner.block.keyboard-block").assertIsFocused()
        editor.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(0, 5, false)) }
        ui.waitForIdle()
        editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 5)))
        ui.waitUntil(3_000) { toolbarShows.get() > 0 }

        // Also verify non-collapsed accessibility SetSelection opens the toolbar while buffered characters flush.
        acknowledge("toolbar-buffered-block", "", 0, selectionRevision = 1)
        val bufferedEditor = ui.onNodeWithTag("field.outliner.block.toolbar-buffered-block").assertIsFocused()
        val bufferedConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(bufferedConnection.commitText("a", 1))
            assertTrue(bufferedConnection.commitText("b", 1))
        }
        assertEquals("a", bufferedEditor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        toolbarShows.set(0)
        bufferedEditor.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(0, 1, false)) }
        ui.waitForIdle()
        bufferedEditor.assertTextEquals("ab")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 1)))
        ui.waitUntil(3_000) { toolbarShows.get() > 0 }
    }

    @Test fun typingThrottleSemanticsSelectionPreservesActiveComposition() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        ui.runOnIdle { assertTrue(connection.setComposingText("ni", 1)) }
        editor.assertTextEquals("ni")

        editor.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(1, 1, false)) }
        ui.waitForIdle()
        editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(1)))

        ui.runOnIdle { assertTrue(connection.setComposingText("nih", 1)) }
        ui.waitForIdle()
        editor.assertTextEquals("nih")
    }

    @Test fun typingThrottleSemanticsSelectionClampsToHandoffPrefix() {
        val (next, typingConnection) = beginNextBlockComposition(
            appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250),
        )
        // Untransformed caret inside the composing suffix (past 5-char retained prefix "Hello")
        // keeps the handoff composition intact (TextCompositionRange is reported in InputText coordinates).
        next.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(6, 6, true)) }
        ui.waitForIdle()
        next.assertTextEquals("ni")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(1)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, TextRange(5, 7)))

        ui.runOnIdle { assertTrue(typingConnection.setComposingText("nih", 1)) }
        ui.waitForIdle()
        next.assertTextEquals("nih")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, TextRange(5, 8)))

        // Untransformed selection overlapping the retained prefix is clamped by inputTransformation
        // to the handoff boundary (5..6 -> visible 0..1), never selecting into "Hello".
        next.performSemanticsAction(SemanticsActions.SetSelection) { assertTrue(it(0, 6, true)) }
        ui.waitForIdle()
        next.assertTextEquals("nih")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 1)))

        val connection = inputConnection()
        ui.runOnIdle { assertTrue(connection.commitText("X", 1)) }
        ui.waitForIdle()
        next.assertTextEquals("Xih")
    }

    @Test fun typingThrottleSemanticsInsertTextAndSetTextHandleBufferedText() {
        val editor = render("", appearance = EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        val connection = inputConnection()

        ui.runOnIdle {
            assertTrue(connection.commitText("a", 1))
            assertTrue(connection.commitText("b", 1))
        }
        assertEquals("a", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        editor.performSemanticsAction(SemanticsActions.InsertTextAtCursor) { assertTrue(it(AnnotatedString("c"))) }
        ui.waitForIdle()
        editor.assertTextEquals("abc")

        acknowledge("settext-block", "", 0, selectionRevision = 1)
        val setTextEditor = ui.onNodeWithTag("field.outliner.block.settext-block").assertIsFocused()
        val setTextConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(setTextConnection.commitText("a", 1))
            assertTrue(setTextConnection.commitText("b", 1))
        }
        assertEquals("a", setTextEditor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        setTextEditor.performSemanticsAction(SemanticsActions.SetText) { assertTrue(it(AnnotatedString("a"))) }
        Thread.sleep(400)
        ui.waitForIdle()
        setTextEditor.assertTextEquals("a")
    }

    @Test fun typingThrottleHardwareKeyBurstDeadKeyFocusLossAndSwitchOff() {
        val registry = logseqExtensionRegistry()
        backend = LuiBackend(onEvent = { events.add(it) }, extensions = registry)
        val ops = JSONArray().put(JSONObject().put("op", "create-node").put("id", 1).put("kind", "root"))
            .put(JSONObject().put("op", "create-extension").put("id", 2).put("identifier", "outliner-editor")
                .put("fingerprint", registry.registration("outliner-editor")!!.fingerprint))
            .put(JSONObject().put("op", "insert-child").put("parent", 1).put("child", 2).put("index", 0))
        mapOf("block-id" to "hw-block", "title" to "", "caret-utf16-offset" to 0,
            "selection-revision" to 0, "focus-enabled" to true, "completion-active" to false, "input-policy" to "{}").forEach { (name, value) ->
            ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2).put("property", name).put("value", value))
        }
        assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", 1).put("ops", ops).toString()))

        var appearance by mutableStateOf(EditorAppearance(typingRedrawThrottle = TypingRedrawThrottle.Ms250))
        lateinit var focusSinkRequester: FocusRequester
        ui.setContent {
            focusSinkRequester = remember { FocusRequester() }
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalEditorAppearance provides appearance) {
                    Column {
                        backend.Content(1)
                        Box(Modifier.size(16.dp).testTag("throttle.focus-sink").focusRequester(focusSinkRequester).focusable())
                    }
                }
            }
        }
        val editor = ui.onNodeWithTag("field.outliner.block.hw-block").assertIsFocused()

        fun dispatchHardwareKey(view: View, keyCode: Int) {
            view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, keyCode))
            view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, keyCode))
        }

        // 1. Direct hardware KeyEvent burst: first key commits immediately, rest buffer until trailing timer.
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_A)
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_B)
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_C)
        }
        assertEquals("a", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.waitUntil(3_000) { editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "abc" }

        // 2. Dead key mid-burst flushes buffered text synchronously and lets the dead-key sequence pass through.
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_D)
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_E)
            val acuteDeadKey = KeyCharacterMap.COMBINING_ACCENT or 0x00B4
            val deadDown = object : AndroidKeyEvent(ACTION_DOWN, KEYCODE_UNKNOWN) {
                override fun getUnicodeChar(): Int = acuteDeadKey
                override fun getUnicodeChar(metaState: Int): Int = acuteDeadKey
            }
            view.dispatchKeyEvent(deadDown)
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_E)
        }
        ui.waitForIdle()
        val afterDeadKey = editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("abcdeé", afterDeadKey)

        // 3. Focus loss mid-burst flushes buffered text synchronously before the 250 ms timer can run.
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_F)
            dispatchHardwareKey(view, AndroidKeyEvent.KEYCODE_G)
        }
        assertEquals("${afterDeadKey}f", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.runOnIdle { focusSinkRequester.requestFocus() }
        editor.assertIsNotFocused()
            .assertTextEquals("${afterDeadKey}fg")

        // 4. Switching throttle to Off mid-burst flushes buffered text immediately and returns to pass-through.
        editor.performClick()
        editor.assertIsFocused()
        val connection = inputConnection()
        ui.runOnIdle {
            assertTrue(connection.commitText("h", 1))
            assertTrue(connection.commitText("i", 1))
        }
        assertEquals("${afterDeadKey}fgh", editor.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        ui.runOnIdle { appearance = appearance.copy(typingRedrawThrottle = TypingRedrawThrottle.Off) }
        ui.waitForIdle()
        editor.assertTextEquals("${afterDeadKey}fghi")
        ui.runOnIdle { assertTrue(connection.commitText("j", 1)) }
        ui.waitForIdle()
        editor.assertTextEquals("${afterDeadKey}fghij")
    }

    @Test fun tappingAnotherBlockAppliesItsTextAndCaretInOneFrame() {
        render("Source block")
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnUiThread {
                val ops = JSONArray()
                mapOf("block-id" to "target-block", "title" to "Target 中文 📝",
                    "caret-utf16-offset" to 7).forEach { (name, value) ->
                    ops.put(JSONObject().put("op", "set-extension-prop").put("id", 2)
                        .put("property", name).put("value", value))
                }
                assertTrue(backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
            }
            ui.mainClock.advanceTimeByFrame()
            ui.onNodeWithTag("field.outliner.block.target-block").assertIsFocused().assertTextEquals("Target 中文 📝")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(7)))
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun softwareKeyboardNextCreatesOneBlockWithoutCommittingANewline() {
        val editor = render("")
        assertEquals(EditorInfo.IME_ACTION_NEXT, editorInfo().imeOptions and EditorInfo.IME_MASK_ACTION)
        editor.performTextInput("Native keyboard")
        editor.performImeAction()
        editor.assertTextEquals("Native keyboard")
        editor.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange("Native keyboard".length)))
        ui.runOnIdle { assertEquals(1, events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" }) }
    }

    @Test fun softwareKeyboardNextHandsOffWhileTheNextWordIsComposing() {
        assertNextBlockKeepsComposition(reopenInBatch = false)
    }

    @Test fun softwareKeyboardNextKeepsCompositionWhenImeFinishesAndReopensItInABatch() {
        assertNextBlockKeepsComposition(reopenInBatch = true)
    }

    @Test fun softwareKeyboardNextFinishesCompositionAtTheEndOfAnImeBatch() {
        val (next, connection) = beginNextBlockComposition()
        ui.runOnIdle {
            assertTrue(connection.beginBatchEdit())
            assertTrue(connection.finishComposingText())
            connection.endBatchEdit()
        }
        next.assertTextEquals("ni")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, null))
    }

    private fun assertNextBlockKeepsComposition(reopenInBatch: Boolean) {
        val (next, typingConnection) = beginNextBlockComposition()
        ui.runOnIdle {
            if (reopenInBatch) {
                assertTrue(typingConnection.beginBatchEdit())
                assertTrue(typingConnection.beginBatchEdit())
                assertTrue(typingConnection.finishComposingText())
                assertTrue(typingConnection.endBatchEdit())
            }
            assertTrue(if (Build.VERSION.SDK_INT >= 33) typingConnection.setComposingRegion(0, "ni".length, null)
                else typingConnection.setComposingRegion(0, "ni".length))
            assertTrue(typingConnection.setComposingText("nih", 1))
            if (reopenInBatch) typingConnection.endBatchEdit()
        }
        next.assertTextEquals("nih")
        ui.runOnIdle { assertTrue(typingConnection.commitText("你", 1)) }
        next.assertIsFocused().assertTextEquals("你")
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any {
            it.name == "text-change" && it.values["title"] == "你"
        } }
    }

    private fun beginNextBlockComposition(
        appearance: EditorAppearance = EditorAppearance(),
    ): Pair<SemanticsNodeInteraction, InputConnection> {
        val editor = render("", appearance = appearance)
        val connection = inputConnection()
        ui.runOnIdle { assertTrue(connection.commitText("Hello", 1)) }
        editor.assertTextEquals("Hello")
        ui.runOnIdle { assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_NEXT)) }
        assertSplit("Hello")
        val typingConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(typingConnection.setComposingRegion(0, "Hello".length))
            assertTrue(typingConnection.setComposingText("ni", 1))
        }
        acknowledge("next-block", "", 0)
        val next = ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("ni")
        return next to typingConnection
    }

    @Test fun softwareKeyboardCanConfirmACandidateInTheCurrentBlock() {
        val editor = render("Draft ")
        val connection = inputConnection()
        ui.runOnIdle {
            assertTrue(connection.setComposingText("nihao", 1))
            assertTrue(connection.commitText("你好", 1))
        }
        assertCommittedInCurrentBlock(editor, "Draft 你好")
    }

    @Test fun softwareKeyboardPublishesSlashQueriesBeforeFinishingComposition() {
        val editor = render("")
        val connection = inputConnection()
        ui.runOnIdle { assertTrue(connection.commitText("/", 1)) }
        assertCommittedInCurrentBlock(editor, "/")
        for (query in listOf("d", "date")) {
            ui.runOnIdle { assertTrue(connection.setComposingText(query, 1)) }
            val title = "/$query"
            ui.waitUntil(5_000) {
                events.filterIsInstance<LuiEvent.Extension>().any {
                    it.name == "composing-text-change" && it.values["title"] == title &&
                        it.values["caret-utf16-offset"] == title.length
                }
            }
            acknowledge("keyboard-block", title, title.length)
            editor.assertIsFocused().assertTextEquals(title)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, TextRange(1, title.length)))
        }
        ui.runOnIdle { assertTrue(connection.finishComposingText()) }
        assertCommittedInCurrentBlock(editor, "/date")
    }

    @Test fun softwareKeyboardNextSplitsImmediatelyWithAnActiveComposition() {
        render("")
        val connection = inputConnection()
        ui.runOnIdle {
            assertTrue(connection.setComposingText("Hello", 1))
            connection.beginBatchEdit()
            assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_NEXT))
            connection.endBatchEdit()
            // Some IMEs reopen composition on the submitted word before the model acknowledges the split.
            assertTrue(connection.setComposingRegion(0, "Hello".length))
        }
        assertSplit("Hello")
        acknowledge("next-block", "", 0)
        val next = ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("")
        next.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, null))
        val nextConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(nextConnection.setComposingText("World", 1))
            assertTrue(nextConnection.performEditorAction(EditorInfo.IME_ACTION_NEXT))
            val returns = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "return" }
            assertEquals(listOf("Hello", "World"), returns.map { it.values["title"] })
        }
    }

    @Test fun hardwareEnterCommitsCompositionBeforeSplitting() {
        val editor = render("")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setComposingText("日本語", 1))
            assertTrue(view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)))
            view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER))
        }
        assertCommittedInCurrentBlock(editor, "日本語")
        editor.performKeyInput { pressKey(Key.Enter) }
        assertSplit("日本語")
    }

    @Test fun preImeEnterSplitsWhenTheKeyboardMarksUnchangedTextAsComposing() {
        render("Draft")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setSelection(0, 0))
            assertTrue(connection.setComposingRegion(0, 5))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER)))
        }
        ui.runOnIdle {
            val split = events.filterIsInstance<LuiEvent.Extension>().single { it.name == "return" }
            assertEquals("Draft", split.values["title"])
            assertEquals(0, split.values["caret-utf16-offset"])
        }
    }

    @Test fun preImeEnterLetsTheKeyboardReplaceItsCandidateBeforeSplitting() {
        val editor = render("Draft ")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setComposingText("nihao", 1))
            assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)))
            assertTrue(connection.commitText("你好", 1))
            assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER)))
        }
        assertCommittedInCurrentBlock(editor, "Draft 你好")
        editor.performKeyInput { pressKey(Key.Enter) }
        assertSplit("Draft 你好")
    }

    @Test fun keyboardNewlineCommitsCompositionBeforeSplitting() {
        val editor = render("Draft ")
        val connection = inputConnection()
        ui.runOnIdle {
            assertTrue(connection.setComposingText("你好", 1))
            assertTrue(connection.commitText("\n", 1))
        }
        assertCommittedInCurrentBlock(editor, "Draft 你好")
        val nextConnection = inputConnection()
        ui.runOnIdle {
            assertTrue(if (Build.VERSION.SDK_INT >= 33) nextConnection.commitText("\n", 1, null)
                else nextConnection.commitText("\n", 1))
        }
        assertSplit("Draft 你好")
    }

    @Test fun softwareBackspaceOnAnEmptyBlockRequestsOneStructuralDelete() {
        render("")
        val connection = inputConnection()
        ui.runOnIdle {
            connection.beginBatchEdit()
            assertTrue(connection.setSelection(0, 0))
            assertTrue(connection.deleteSurroundingText(1, 0))
            assertTrue(connection.setSelection(0, 0))
            assertTrue(backspaceEvents().isEmpty())
            connection.endBatchEdit()
            val backspace = backspaceEvents().single()
            assertEquals("", backspace.values["title"])
            assertEquals(0, backspace.values["selection-length"])
        }
    }

    @Test fun softwareBackspaceInCodePointsDeletesTextBeforeRemovingTheEmptyBlock() {
        val editor = render("🙂")
        val connection = inputConnection()
        ui.runOnIdle {
            connection.beginBatchEdit()
            assertTrue(connection.deleteSurroundingTextInCodePoints(1, 0))
            connection.endBatchEdit()
        }
        editor.assertTextEquals("")
        ui.runOnIdle {
            assertTrue(backspaceEvents().isEmpty())
            assertTrue(connection.deleteSurroundingTextInCodePoints(1, 0))
            assertEquals(1, backspaceEvents().size)
        }
    }

    @Test fun repeatedSoftwareBackspaceInOneImeBatchRemovesTheEmptyBlock() {
        val editor = render("🙂")
        val connection = inputConnection()
        ui.runOnIdle {
            connection.beginBatchEdit()
            connection.beginBatchEdit()
            assertTrue(connection.deleteSurroundingTextInCodePoints(1, 0))
            assertTrue(connection.setSelection(0, 0))
            assertTrue(connection.deleteSurroundingText(1, 0))
            connection.endBatchEdit()
            assertTrue(backspaceEvents().isEmpty())
            connection.endBatchEdit()
            assertEquals("", backspaceEvents().single().values["title"])
        }
        editor.assertTextEquals("")
    }

    @Test fun movingTheCaretDuringAnImeBatchKeepsTheBlock() {
        val editor = render("a")
        val connection = inputConnection()
        ui.runOnIdle {
            connection.beginBatchEdit()
            assertTrue(connection.setSelection(0, 0))
            assertTrue(connection.deleteSurroundingText(1, 0))
            assertTrue(connection.setSelection(1, 1))
            assertTrue(connection.deleteSurroundingText(1, 0))
            connection.endBatchEdit()
            assertTrue(backspaceEvents().isEmpty())
        }
        editor.assertTextEquals("")
    }

    @Test fun deletingNewTextInTheSameImeBatchKeepsTheBlock() {
        val editor = render("")
        val connection = inputConnection()
        ui.runOnIdle {
            connection.beginBatchEdit()
            assertTrue(connection.commitText("x", 1))
            assertTrue(connection.deleteSurroundingText(1, 0))
            connection.endBatchEdit()
            assertTrue(backspaceEvents().isEmpty())
        }
        editor.assertTextEquals("")
    }

    private fun backspaceEvents() = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "backspace" }

    private fun assertCommittedInCurrentBlock(editor: SemanticsNodeInteraction, title: String) {
        editor.assertIsFocused().assertTextEquals(title)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(title.length)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, null))
        ui.runOnIdle { assertFalse(events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" }) }
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any {
            it.name == "text-change" && it.values["title"] == title
        } }
    }

    private fun assertSplit(title: String) {
        ui.runOnIdle {
            val split = events.filterIsInstance<LuiEvent.Extension>().single { it.name == "return" }
            assertEquals(title, split.values["title"])
            assertEquals(title.length, split.values["caret-utf16-offset"])
        }
    }

    @Test fun tabAndShiftTabMoveBlocksWithoutChangingLocalTextOrSelection() {
        val editor = render("Hello 中文 📝 world")
        editor.performTextInputSelection(TextRange(11, 6))
        // Compare with the selection actually established by the native test action,
        // including its direction, before either structural key is dispatched.
        val before = editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(TextRange(6, 11), TextRange(before.min, before.max))
        editor.performKeyInput { pressKey(Key.Tab) }
        editor.assertIsFocused().assertTextEquals("Hello 中文 📝 world")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, before))
        editor.performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Tab); keyUp(Key.ShiftLeft) }
        editor.assertIsFocused().assertTextEquals("Hello 中文 📝 world")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, before))
        ui.runOnIdle {
            val moves = toolbarEvents()
            assertEquals(listOf("indent", "outdent"), moves.map { it.values["action"] })
            assertTrue(moves.all { it.values["title"] == "Hello 中文 📝 world" && it.values["caret-utf16-offset"] == before.start })
        }
    }

    @Test fun preImeTabPreservesUnpublishedTextAndActiveComposition() {
        val editor = render("Draft ")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.setComposingText("nihao", 1))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_TAB)))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_TAB)))
            val event = toolbarEvents().single()
            assertEquals("Draft nihao", event.values["title"])
            assertEquals(11, event.values["caret-utf16-offset"])
            assertEquals(true, event.values["composing"])
        }
        acknowledge("keyboard-block", "Draft nihao", 11)
        editor.assertIsFocused().assertTextEquals("Draft nihao")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextCompositionRange, TextRange(6, 11)))
    }

    @Test fun tabWaitsForEnterHandoffAndRunsBeforeTheFollowingEnter() {
        val editor = render("First")
        editor.performKeyInput { pressKey(Key.Enter) }
        editor.performTextInput("Second")
        editor.performKeyInput { pressKey(Key.Tab); pressKey(Key.Enter) }
        editor.performTextInput("Third")
        ui.runOnIdle { assertTrue(toolbarEvents().isEmpty()) }
        acknowledge("second-block", "", 0)
        ui.runOnIdle {
            val structural = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "return" || it.name == "toolbar-action" }
            assertEquals(listOf("return", "toolbar-action", "return"), structural.map { it.name })
            assertEquals(listOf("First", "Second", "Second"), structural.map { it.values["title"] })
            assertEquals("indent", structural[1].values["action"])
        }
        acknowledge("third-block", "", 0)
        ui.onNodeWithTag("field.outliner.block.third-block").assertIsFocused().assertTextEquals("Third")
    }

    @Test fun tabAfterAnEnterHandoffKeepsTypingInTheAcknowledgedBlock() {
        val editor = render("First")
        editor.performKeyInput { pressKey(Key.Enter); pressKey(Key.Tab) }
        editor.performTextInput("Next")
        acknowledge("next-block", "", 0)
        val next = ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("Next")
        ui.runOnIdle {
            val action = toolbarEvents().single()
            assertEquals("Next", action.values["title"])
            assertEquals(4, action.values["caret-utf16-offset"])
        }
        next.performTextInput(" text")
        next.assertTextEquals("Next text")
    }

    @Test fun openCompletionUsesTheExistingReturnActionBeforeIndenting() {
        val editor = render("/date")
        ui.runOnIdle {
            val ops = JSONArray().put(JSONObject().put("op", "set-extension-prop").put("id", 2)
                .put("property", "completion-active").put("value", true))
            assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
        }
        editor.performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Tab); keyUp(Key.ShiftLeft) }
        editor.assertIsFocused().assertTextEquals("/date")
        ui.runOnIdle { assertTrue(toolbarEvents().isEmpty()) }
        editor.performKeyInput { pressKey(Key.Tab) }
        assertSplit("/date")
        ui.runOnIdle { assertTrue(toolbarEvents().isEmpty()) }
    }

    @Test fun completionWithoutResultsKeepsTextTypedImmediatelyBeforeTab() {
        val editor = render("/zzzzzz")
        ui.runOnIdle {
            val ops = JSONArray().put(JSONObject().put("op", "set-extension-prop").put("id", 2)
                .put("property", "completion-active").put("value", true))
            assertTrue(backend.lastError, backend.applyJson(JSONObject().put("generation", ++generation).put("ops", ops).toString()))
        }
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.commitText("x", 1))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_TAB)))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_TAB)))
            val returned = events.filterIsInstance<LuiEvent.Extension>().single { it.name == "return" }
            assertEquals("/zzzzzzx", returned.values["title"])
            assertEquals(8, returned.values["caret-utf16-offset"])
        }
        // A no-result core response acknowledges the same editor with its atomic draft.
        acknowledge("keyboard-block", "/zzzzzzx", 8, selectionRevision = 1)
        editor.assertIsFocused().assertTextEquals("/zzzzzzx")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(8)))
        ui.runOnIdle { assertTrue(toolbarEvents().isEmpty()) }
    }

    @Test fun tabDuringHandoffDoesNotHideAnUnobservedImeCandidateFromPreImeEnter() {
        val editor = render("First")
        editor.performKeyInput { pressKey(Key.Enter) }
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            // No frame/snapshot observer runs between composition, Tab and Enter.
            assertTrue(connection.setComposingText("ni", 1))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_TAB)))
            assertTrue(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_TAB)))
            assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)))
            assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER)))
            assertEquals(1, events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" })
            assertTrue(connection.commitText("你", 1))
        }
        acknowledge("next-block", "", 0)
        ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("你")
        ui.runOnIdle { assertEquals("你", toolbarEvents().single().values["title"]) }
    }

    @Test fun codeAndModifiedTabsDoNotRequestStructuralMoves() {
        render("code", """{"code":true,"multiline":true}""")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            for (modifier in listOf(0, AndroidKeyEvent.META_SHIFT_ON, AndroidKeyEvent.META_CTRL_ON,
                AndroidKeyEvent.META_ALT_ON, AndroidKeyEvent.META_META_ON)) {
                assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(0, 0, AndroidKeyEvent.ACTION_DOWN,
                    AndroidKeyEvent.KEYCODE_TAB, 0, modifier)))
            }
            assertTrue(toolbarEvents().isEmpty())
        }
    }

    @Test fun controlAltAndMetaTabPassThroughInOrdinaryBlocks() {
        render("Draft")
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            for (modifier in listOf(AndroidKeyEvent.META_CTRL_ON, AndroidKeyEvent.META_ALT_ON, AndroidKeyEvent.META_META_ON)) {
                assertFalse(view.dispatchKeyEventPreIme(AndroidKeyEvent(0, 0, AndroidKeyEvent.ACTION_DOWN,
                    AndroidKeyEvent.KEYCODE_TAB, 0, modifier)))
            }
            assertTrue(toolbarEvents().isEmpty())
        }
    }

    private fun toolbarEvents() = events.filterIsInstance<LuiEvent.Extension>().filter { it.name == "toolbar-action" }

    @Test fun shiftEnterInsertsANewlineWithoutSplittingTheBlock() {
        val editor = render("Draft 中文 📝")
        editor.performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Enter); keyUp(Key.ShiftLeft) }
        editor.assertTextEquals("Draft 中文 📝\n")
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any { it.name == "text-change" } }
        ui.runOnIdle { assertFalse(events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" }) }
    }

    @Test fun shiftEnterReplacesAReversedUnicodeSelectionAtTheCorrectCaret() {
        val editor = render("Hello 中文 📝 world")
        editor.performTextInputSelection(TextRange(11, 6))
        editor.performKeyInput { keyDown(Key.ShiftRight); pressKey(Key.Enter); keyUp(Key.ShiftRight) }
        editor.assertTextEquals("Hello \n world")
        editor.performTextInput("Next")
        editor.assertTextEquals("Hello \nNext world")
        ui.runOnIdle { assertFalse(events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" }) }
    }

    @Test fun ordinaryEnterStillSplitsAndPastedMultilineTextStaysInOneBlock() {
        val editor = render("Draft")
        editor.performTextInput(" multiple\nlines")
        editor.assertTextEquals("Draft multiple\nlines")
        pressHardwareEnterWithoutComposition()
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" } }
        ui.runOnIdle { assertEquals(1, events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" }) }
    }
    @Test fun codeEnterInsertsLinesAndShiftEnterCreatesOneBlock() {
        val editor = render("6*7", """{"code":true,"multiline":true}""")
        editor.performKeyInput { pressKey(Key.Enter) }
        editor.assertTextEquals("6*7\n")
        editor.performTextInput("last*3\n")
        editor.assertTextEquals("6*7\nlast*3\n")
        ui.runOnIdle { assertFalse(events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" }) }
        editor.performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.Enter); keyUp(Key.ShiftLeft) }
        ui.waitUntil(5_000) { events.filterIsInstance<LuiEvent.Extension>().any { it.name == "return" } }
        ui.runOnIdle { assertEquals(1, events.filterIsInstance<LuiEvent.Extension>().count { it.name == "return" }) }
    }

    @Test fun codeShiftEnterReplacesUnicodeSelectionAndPreservesHandoffTyping() {
        val editor = render("Hello 中文 📝 world", """{"code":true,"multiline":true}""")
        editor.performTextInputSelection(TextRange(11, 6))
        editor.performKeyInput { keyDown(Key.ShiftRight); pressKey(Key.Enter); keyUp(Key.ShiftRight) }
        ui.runOnIdle {
            val split = events.filterIsInstance<LuiEvent.Extension>().single { it.name == "return" }
            assertEquals("Hello  world", split.values["title"])
            assertEquals(6, split.values["caret-utf16-offset"])
        }
        editor.performTextInput("Next")
        acknowledge("next-block", " world", 0)
        ui.onNodeWithTag("field.outliner.block.next-block").assertIsFocused().assertTextEquals("Next world")
    }

    @Test fun savedWritingAssistanceFlagsReachTheNativeKeyboardAndUpdateWithoutLosingSelection() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("logseq", android.content.Context.MODE_PRIVATE)
        val before = preferences.all
        try {
            preferences.edit().putBoolean("logseq.editor.autoCorrection", false)
                .putBoolean("logseq.editor.spellCheck", true).commit()
            val editor = render("Hello 中文")
            editor.performTextInputSelection(TextRange(6, 8))
            assertEquals(0, editorInfo().inputType and android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
            assertEquals(0, editorInfo().inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            ui.runOnIdle {
                preferences.edit().putBoolean("logseq.editor.autoCorrection", true)
                    .putBoolean("logseq.editor.spellCheck", false).commit()
            }
            ui.waitForIdle()
            assertTrue(editorInfo().inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
            editor.assertTextEquals("Hello 中文")
            editor.performTextInput("world")
            editor.assertTextEquals("Hello world")
        } finally {
            preferences.edit().apply {
                listOf("logseq.editor.autoCorrection", "logseq.editor.spellCheck").forEach { key ->
                    if (before.containsKey(key)) putBoolean(key, before[key] as Boolean) else remove(key)
                }
            }.commit()
        }
    }

    @Test fun enabledWritingAssistancePreservesMultilineAndSentenceCapitalization() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("logseq", android.content.Context.MODE_PRIVATE)
        val before = preferences.all
        try {
            preferences.edit().putBoolean("logseq.editor.autoCorrection", true)
                .putBoolean("logseq.editor.spellCheck", true).commit()
            render("Draft")
            val type = editorInfo().inputType
            assertTrue(type and android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0)
            assertTrue(type and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
            assertTrue(type and android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0)
            assertEquals(0, type and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        } finally {
            preferences.edit().apply {
                listOf("logseq.editor.autoCorrection", "logseq.editor.spellCheck").forEach { key ->
                    if (before.containsKey(key)) putBoolean(key, before[key] as Boolean) else remove(key)
                }
            }.commit()
        }
    }

    private fun editorInfo() = EditorInfo().also { inputConnection(it) }

    private fun pressHardwareEnterWithoutComposition() {
        ui.runOnIdle {
            val view = requireNotNull(findEditorView())
            val connection = requireNotNull(view.onCreateInputConnection(EditorInfo()))
            assertTrue(connection.finishComposingText())
            assertTrue(view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_ENTER)))
            view.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_ENTER))
        }
    }

    private fun findEditorView(): View? {
        fun find(view: View): View? {
            if (view.onCheckIsTextEditor()) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::find)
    }

    private fun inputConnection(attributes: EditorInfo = EditorInfo()) = ui.runOnIdle {
        requireNotNull(findEditorView()?.onCreateInputConnection(attributes)) { "No native editor connection" }
    }
}
