package com.logseq.logseq

import android.text.InputType
import android.view.KeyEvent
import androidx.compose.ui.text.TextRange
import com.logseq.logseq.ui.extensions.CoalesceResult
import com.logseq.logseq.ui.extensions.FlushedTypingBuffer
import com.logseq.logseq.ui.extensions.TypingRedrawCoalescer
import com.logseq.logseq.ui.extensions.VirtualExtractedText
import com.logseq.logseq.ui.extensions.VirtualSurroundingText
import com.logseq.logseq.ui.extensions.adjustSelectionAfterAnchorInsert
import com.logseq.logseq.ui.extensions.effectiveCursorCapsModes
import com.logseq.logseq.ui.extensions.extractThrottleableKeyText
import com.logseq.logseq.ui.extensions.isBareModifierKeyCode
import com.logseq.logseq.ui.extensions.isDeadKeyUnicode
import com.logseq.logseq.ui.extensions.isThrottleablePlainText
import com.logseq.logseq.ui.extensions.virtualExtractedText
import com.logseq.logseq.ui.extensions.virtualSurroundingText
import com.logseq.logseq.ui.extensions.virtualTextBeforeCursor
import org.junit.Assert.*
import org.junit.Test

class EditorTypingThrottleTest {

    @Test fun offModePassesThroughWithoutBuffering() {
        var now = 0L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 0L, clockMs = { now })
        for (ch in listOf("a", "b", "c")) {
            assertEquals(CoalesceResult.CommitNow(ch, flushedPending = false), coalescer.submit(ch))
            assertFalse(coalescer.hasPending)
            assertNull(coalescer.anchorOffset)
            assertNull(coalescer.anchorText)
            now += 10L
        }
        assertNull(coalescer.onTimerExpired())
        assertNull(coalescer.flush())
    }

    @Test fun leadingEdgeCommitsImmediatelyAndBurstCoalescesWithExactTrailingDelay() {
        var now = 0L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 180L, clockMs = { now })

        // First char even at t=0 commits immediately (0 ms added lag).
        assertEquals(CoalesceResult.CommitNow("h", flushedPending = false), coalescer.submit("h", anchorOffset = 0, anchorText = ""))
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.anchorOffset)

        // Rapid burst within 180 ms buffers without mutating editor state and captures the anchor once.
        now = 40L
        assertEquals(CoalesceResult.Buffered(delayMs = 140L, needsTimer = true), coalescer.submit("e", anchorOffset = 1, anchorText = "h"))
        assertEquals(1, coalescer.anchorOffset)
        assertEquals("h", coalescer.anchorText)
        now = 90L
        assertEquals(CoalesceResult.Buffered(delayMs = 90L, needsTimer = false), coalescer.submit("l", anchorOffset = 1, anchorText = "h"))
        now = 140L
        assertEquals(CoalesceResult.Buffered(delayMs = 40L, needsTimer = false), coalescer.submit("l", anchorOffset = 1, anchorText = "h"))
        now = 179L
        assertEquals(CoalesceResult.Buffered(delayMs = 1L, needsTimer = false), coalescer.submit("o", anchorOffset = 1, anchorText = "h"))
        assertTrue(coalescer.hasPending)
        assertEquals("ello", coalescer.pendingText)
        assertEquals(4, coalescer.pendingLength)
        assertEquals(1, coalescer.anchorOffset)

        // Trailing timer fires at t=180 ms -> single atomic flush of "ello" and clears anchor.
        now = 180L
        assertEquals(FlushedTypingBuffer("ello", anchorOffset = 1, anchorText = "h"), coalescer.onTimerExpired())
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.anchorOffset)
        assertNull(coalescer.anchorText)
        assertNull(coalescer.onTimerExpired())

        // Continuous fast typing right after trailing flush starts a fresh 180 ms window with new anchor.
        now = 200L
        assertEquals(CoalesceResult.Buffered(delayMs = 160L, needsTimer = true), coalescer.submit(" ", anchorOffset = 5, anchorText = "hello"))
        now = 250L
        assertEquals(CoalesceResult.Buffered(delayMs = 110L, needsTimer = false), coalescer.submit("w", anchorOffset = 5, anchorText = "hello"))
        now = 360L
        assertEquals(FlushedTypingBuffer(" w", anchorOffset = 5, anchorText = "hello"), coalescer.onTimerExpired())

        // After a pause >= 180 ms, the next character commits immediately on the leading edge again.
        now = 540L
        assertEquals(CoalesceResult.CommitNow("!", flushedPending = false), coalescer.submit("!", anchorOffset = 7, anchorText = "hello w"))
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.anchorOffset)
    }

    @Test fun anchorLifecycleCoversCapturePreservationFlushDiscardAndOverdueCommit() {
        var now = 100L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 150L, clockMs = { now })

        // Leading commit leaves anchor null
        coalescer.submit("a", anchorOffset = 0, anchorText = "")
        assertNull(coalescer.anchorOffset)
        assertNull(coalescer.anchorText)

        // First buffered char captures anchor; subsequent chars preserve the original anchor
        now = 120L
        coalescer.submit("b", anchorOffset = 1, anchorText = "a")
        assertEquals(1, coalescer.anchorOffset)
        assertEquals("a", coalescer.anchorText)

        now = 140L
        coalescer.submit("c", anchorOffset = 99, anchorText = "ignored")
        assertEquals(1, coalescer.anchorOffset)
        assertEquals("a", coalescer.anchorText)

        // Discard clears pending, anchor, and window
        coalescer.discard(resetWindow = true)
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.anchorOffset)
        assertNull(coalescer.anchorText)

        // After discard(resetWindow = true), next char commits immediately on leading edge
        now = 150L
        assertEquals(CoalesceResult.CommitNow("x", flushedPending = false), coalescer.submit("x", anchorOffset = 0, anchorText = ""))

        // Overdue commit carries the captured anchor and clears it afterwards
        now = 170L
        coalescer.submit("y", anchorOffset = 1, anchorText = "x")
        assertEquals(1, coalescer.anchorOffset)
        now = 350L
        assertEquals(
            CoalesceResult.CommitNow("yz", flushedPending = true, anchorOffset = 1, anchorText = "x"),
            coalescer.submit("z", anchorOffset = 1, anchorText = "x"),
        )
        assertNull(coalescer.anchorOffset)
        assertNull(coalescer.anchorText)
    }

    @Test fun overdueCharacterAfterWindowExpiryCommitsPendingAndNewCharacterAtomically() {
        var now = 1000L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 120L, clockMs = { now })

        assertEquals(CoalesceResult.CommitNow("a", flushedPending = false), coalescer.submit("a", anchorOffset = 0, anchorText = ""))
        now = 1030L
        assertEquals(CoalesceResult.Buffered(delayMs = 90L, needsTimer = true), coalescer.submit("b", anchorOffset = 1, anchorText = "a"))
        now = 1060L
        assertEquals(CoalesceResult.Buffered(delayMs = 60L, needsTimer = false), coalescer.submit("c", anchorOffset = 1, anchorText = "a"))

        // Timer was delayed; next character arrives once window already elapsed.
        now = 1125L
        assertEquals(
            CoalesceResult.CommitNow("bcd", flushedPending = true, anchorOffset = 1, anchorText = "a"),
            coalescer.submit("d", anchorOffset = 1, anchorText = "a"),
        )
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.onTimerExpired())

        // Fresh window opened at 1125 ms.
        now = 1150L
        assertEquals(CoalesceResult.Buffered(delayMs = 95L, needsTimer = true), coalescer.submit("e", anchorOffset = 4, anchorText = "abcd"))
    }

    @Test fun structuralFlushDrainsPendingAndResetsWindowForNextLeadingEdge() {
        var now = 500L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 250L, clockMs = { now })

        assertEquals(CoalesceResult.CommitNow("a", flushedPending = false), coalescer.submit("a", anchorOffset = 0, anchorText = ""))
        now = 540L
        assertEquals(CoalesceResult.Buffered(delayMs = 210L, needsTimer = true), coalescer.submit("b", anchorOffset = 1, anchorText = "a"))

        // Structural flush (e.g. Backspace, Arrow, Enter, Focus loss) drains pending and resets window.
        now = 560L
        assertEquals(FlushedTypingBuffer("b", anchorOffset = 1, anchorText = "a"), coalescer.flush(resetWindow = true))
        assertFalse(coalescer.hasPending)
        assertNull(coalescer.anchorOffset)

        // Immediately after a structural flush, the next plain char commits with 0 ms added lag.
        now = 570L
        assertEquals(CoalesceResult.CommitNow("c", flushedPending = false), coalescer.submit("c", anchorOffset = 2, anchorText = "ab"))

        // Structural flush when nothing is pending also resets the throttle window.
        now = 590L
        assertNull(coalescer.flush(resetWindow = true))
        now = 600L
        assertEquals(CoalesceResult.CommitNow("d", flushedPending = false), coalescer.submit("d", anchorOffset = 3, anchorText = "abc"))
    }

    @Test fun adjustSelectionAfterAnchorInsertHandlesAllAnchorRelativePositions() {
        // Inserting "b" (len 1) at anchor 1 in "a" -> "ab" (newLength 2)
        // Collapsed before anchor
        assertEquals(TextRange(0, 0), adjustSelectionAfterAnchorInsert(TextRange(0, 0), anchor = 1, insertedLength = 1, newLength = 2))
        // Range ending at anchor (selecting "a") must stay on "a" without swallowing "b"
        assertEquals(TextRange(0, 1), adjustSelectionAfterAnchorInsert(TextRange(0, 1), anchor = 1, insertedLength = 1, newLength = 2))
        // Collapsed exactly at anchor stays at anchor
        assertEquals(TextRange(1, 1), adjustSelectionAfterAnchorInsert(TextRange(1, 1), anchor = 1, insertedLength = 1, newLength = 2))

        // Mid-string insert: inserting "bc" (len 2) at anchor 1 in "aXYZ" -> "abcXYZ" (newLength 6)
        // Selection strictly after anchor ("YZ" at 2..4 -> 4..6)
        assertEquals(TextRange(4, 6), adjustSelectionAfterAnchorInsert(TextRange(2, 4), anchor = 1, insertedLength = 2, newLength = 6))
        // Selection spanning anchor ("aXY" at 0..3 -> 0..5)
        assertEquals(TextRange(0, 5), adjustSelectionAfterAnchorInsert(TextRange(0, 3), anchor = 1, insertedLength = 2, newLength = 6))
        // Reversed selection spanning anchor preserves direction (3..0 -> 5..0)
        assertEquals(TextRange(5, 0), adjustSelectionAfterAnchorInsert(TextRange(3, 0), anchor = 1, insertedLength = 2, newLength = 6))
        // Out-of-range upper endpoints clamp cleanly to 0..newLength
        assertEquals(TextRange(0, 6), adjustSelectionAfterAnchorInsert(TextRange(0, 10), anchor = 1, insertedLength = 2, newLength = 6))
    }

    @Test fun effectiveCursorCapsModesRespectsInputTypeClassAndCapitalizationFlags() {
        val allCaps = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

        // Normal note block (sentence capitalization)
        val sentenceInput = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertEquals(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, effectiveCursorCapsModes(allCaps, sentenceInput))
        assertEquals(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, effectiveCursorCapsModes(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, sentenceInput))
        assertEquals(0, effectiveCursorCapsModes(InputType.TYPE_TEXT_FLAG_CAP_WORDS, sentenceInput))

        // Code block (KeyboardCapitalization.None)
        val codeInput = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertEquals(0, effectiveCursorCapsModes(allCaps, codeInput))

        // Words + characters
        val wordsAndChars = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        assertEquals(
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS,
            effectiveCursorCapsModes(allCaps, wordsAndChars),
        )

        // Non-text class never reports caps
        assertEquals(0, effectiveCursorCapsModes(allCaps, InputType.TYPE_CLASS_NUMBER))
        assertEquals(0, effectiveCursorCapsModes(allCaps, 0))
    }

    @Test fun longBurstWithSurrogatePairsEmojiCjkAndRtlNeverDropsOrReordersCharacters() {
        var now = 0L
        val coalescer = TypingRedrawCoalescer(initialIntervalMs = 180L, clockMs = { now })
        val tokens = listOf(
            "H", "e", "l", "l", "o", " ",
            "ä", "ö", "ü", "ß", " ",
            "📝", "🎉", "👨‍👩‍👧‍👦", " ",
            "中", "文", " ",
            "א", "ב", "ג", " ",
            "ع", "ر", "ب", "ي",
        )
        val committed = StringBuilder()
        var commitCount = 0

        for ((index, token) in tokens.withIndex()) {
            assertTrue("Expected plain printable token: $token", isThrottleablePlainText(token))
            when (val result = coalescer.submit(token, anchorOffset = committed.length, anchorText = committed.toString())) {
                is CoalesceResult.CommitNow -> {
                    committed.append(result.text)
                    commitCount++
                }
                is CoalesceResult.Buffered -> {
                    if (index % 7 == 6) {
                        // Simulate periodic trailing timer expiry mid-stream
                        now += result.delayMs
                        coalescer.onTimerExpired()?.let {
                            committed.append(it.text)
                            commitCount++
                        }
                        continue
                    }
                }
            }
            now += 25L
        }
        coalescer.onTimerExpired()?.let {
            committed.append(it.text)
            commitCount++
        }

        assertEquals(tokens.joinToString(""), committed.toString())
        assertTrue("Expected far fewer commits than ${tokens.size} keystrokes, got $commitCount", commitCount < tokens.size / 2)
    }

    @Test fun plainTextAndHardwareKeyClassificationRejectsTriggersControlsAndShortcuts() {
        // Accepted plain printable text
        for (plain in listOf("a", "Z", " ", "0", ".", ",", "äöüß", "中文", "📝", "👨‍👩‍👧‍👦", "hello world")) {
            assertTrue("Should accept '$plain'", isThrottleablePlainText(plain))
        }

        // Rejected: empty, autocomplete triggers, newlines, control chars, Unicode separators, lone surrogates
        for (rejected in listOf(
            "", "[", "#", "/", "a[b", "#tag", "/date",
            "\n", "\r", "\r\n", "a\nb", "\t", "\u0000", "\u001F", "\u007F", "\u009F",
            "\u2028", "\u2029", "\uD83D", "\uDCDD",
        )) {
            assertFalse("Should reject '$rejected'", isThrottleablePlainText(rejected))
        }

        // Direct KeyEvent extraction
        assertEquals("a", extractThrottleableKeyText('a'.code, ctrl = false, alt = false, meta = false))
        assertEquals(" ", extractThrottleableKeyText(' '.code, ctrl = false, alt = false, meta = false))
        assertEquals("ß", extractThrottleableKeyText('ß'.code, ctrl = false, alt = false, meta = false))
        assertEquals("📝", extractThrottleableKeyText(0x1F4DD, ctrl = false, alt = false, meta = false))

        assertNull(extractThrottleableKeyText('a'.code, ctrl = true, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('a'.code, ctrl = false, alt = true, meta = false))
        assertNull(extractThrottleableKeyText('a'.code, ctrl = false, alt = false, meta = true))
        assertNull(extractThrottleableKeyText(0, ctrl = false, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('\n'.code, ctrl = false, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('\t'.code, ctrl = false, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('['.code, ctrl = false, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('#'.code, ctrl = false, alt = false, meta = false))
        assertNull(extractThrottleableKeyText('/'.code, ctrl = false, alt = false, meta = false))

        val acuteDeadKey = Int.MIN_VALUE or 0x00B4
        assertTrue(isDeadKeyUnicode(acuteDeadKey))
        assertFalse(isDeadKeyUnicode('e'.code))
        assertNull(extractThrottleableKeyText(acuteDeadKey, ctrl = false, alt = false, meta = false))

        assertTrue(isBareModifierKeyCode(KeyEvent.KEYCODE_SHIFT_LEFT))
        assertTrue(isBareModifierKeyCode(KeyEvent.KEYCODE_SHIFT_RIGHT))
        assertTrue(isBareModifierKeyCode(KeyEvent.KEYCODE_CAPS_LOCK))
        assertFalse(isBareModifierKeyCode(KeyEvent.KEYCODE_A))
        assertFalse(isBareModifierKeyCode(KeyEvent.KEYCODE_DEL))
        assertFalse(isBareModifierKeyCode(KeyEvent.KEYCODE_ENTER))
    }

    @Test fun virtualTextBeforeCursorReflectsBufferedTextAtAnyCaretWithoutFlushing() {
        assertEquals("lo📝!", virtualTextBeforeCursor("Hello", 5, "📝!", 5))
        assertEquals("📝!", virtualTextBeforeCursor("Hello", 5, "📝!", 3))
        assertEquals("!", virtualTextBeforeCursor("Hello", 5, "📝!", 1))
        assertEquals("Hello📝!", virtualTextBeforeCursor("Hello", 5, "📝!", 100))
        assertEquals("", virtualTextBeforeCursor("Hello", 5, "📝!", 0))
        assertNull(virtualTextBeforeCursor("Hello", 5, "📝!", -1))

        // Mid-string caret
        assertEquals("lo my", virtualTextBeforeCursor("Hello World", 5, " my", 5))
        assertEquals("Hello my", virtualTextBeforeCursor("Hello World", 5, " my", 20))

        // Start-of-string caret
        assertEquals("abc", virtualTextBeforeCursor("World", 0, "abc", 10))
        assertEquals("bc", virtualTextBeforeCursor("World", 0, "abc", 2))
    }

    @Test fun virtualSurroundingTextReflectsBufferedTextSelectionAndOffset() {
        // Middle of string: "Hello" + "!!" + " World" => "Hello!! World", virtual caret = 7
        assertEquals(
            VirtualSurroundingText(text = "lo!! Wo", selectionStart = 4, selectionEnd = 4, offset = 3),
            virtualSurroundingText("Hello World", 5, "!!", beforeLength = 4, afterLength = 3),
        )
        // beforeLength smaller than pending.length
        assertEquals(
            VirtualSurroundingText(text = "! Wo", selectionStart = 1, selectionEnd = 1, offset = 6),
            virtualSurroundingText("Hello World", 5, "!!", beforeLength = 1, afterLength = 3),
        )
        // End of string
        assertEquals(
            VirtualSurroundingText(text = "Draft abc", selectionStart = 9, selectionEnd = 9, offset = 0),
            virtualSurroundingText("Draft ", 6, "abc", beforeLength = 50, afterLength = 10),
        )
        // Zero lengths and negative bounds
        assertEquals(
            VirtualSurroundingText(text = "", selectionStart = 0, selectionEnd = 0, offset = 7),
            virtualSurroundingText("Hello World", 5, "!!", beforeLength = 0, afterLength = 0),
        )
        assertNull(virtualSurroundingText("Hello", 5, "a", beforeLength = -1, afterLength = 0))
        assertNull(virtualSurroundingText("Hello", 5, "a", beforeLength = 0, afterLength = -1))
    }

    @Test fun virtualExtractedTextReflectsFullVirtualBufferSelectionAndLineMode() {
        assertEquals(
            VirtualExtractedText(text = "Hello, my World", selectionStart = 9, selectionEnd = 9, singleLine = true),
            virtualExtractedText("Hello World", 5, ", my"),
        )
        assertEquals(
            VirtualExtractedText(text = "Line1\nLine2 📝", selectionStart = 14, selectionEnd = 14, singleLine = false),
            virtualExtractedText("Line1\nLine2", 11, " 📝"),
        )
        assertEquals(
            VirtualExtractedText(text = "abcTail", selectionStart = 3, selectionEnd = 3, singleLine = true),
            virtualExtractedText("Tail", 0, "abc"),
        )
    }
}
