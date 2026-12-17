package com.logseq.logseq.ui.extensions

import android.text.InputType
import android.view.KeyEvent
import androidx.compose.ui.text.TextRange

/** Outcome of feeding a plain printable text chunk into [TypingRedrawCoalescer]. */
internal sealed interface CoalesceResult {
    /** Commit [text] immediately into the editor buffer. [flushedPending] is true if buffered text was merged in. */
    data class CommitNow(
        val text: String,
        val flushedPending: Boolean,
        val anchorOffset: Int? = null,
        val anchorText: String? = null,
    ) : CoalesceResult

    /** Text was appended to the pending buffer. Start a trailing timer for [delayMs] when [needsTimer] is true. */
    data class Buffered(val delayMs: Long, val needsTimer: Boolean) : CoalesceResult
}

/** Snapshot of buffered text drained from [TypingRedrawCoalescer] along with its original anchor. */
internal data class FlushedTypingBuffer(
    val text: String,
    val anchorOffset: Int?,
    val anchorText: String? = null,
)

/**
 * Leading + trailing redraw coalescer for plain printable typing bursts on e-paper.
 *
 * The first character after a pause (`elapsed >= intervalMs`) commits immediately (0 ms added lag).
 * Subsequent plain printable characters arriving within `intervalMs` of the last commit accumulate
 * here before mutating `TextFieldState`, then flush together in one atomic edit when the trailing
 * window expires or before any structural, cursor, IME, or lifecycle event.
 */
internal class TypingRedrawCoalescer(
    initialIntervalMs: Long = 0L,
    private val clockMs: () -> Long,
) {
    private val pending = StringBuilder()
    private var lastCommitMs: Long? = null

    var anchorOffset: Int? = null
        private set

    var anchorText: String? = null
        private set

    var intervalMs: Long = initialIntervalMs.coerceAtLeast(0L)
        set(value) {
            field = value.coerceAtLeast(0L)
        }

    val hasPending: Boolean
        get() = pending.isNotEmpty()

    val pendingText: String
        get() = pending.toString()

    val pendingLength: Int
        get() = pending.length

    fun submit(
        text: CharSequence,
        anchorOffset: Int? = null,
        anchorText: String? = null,
    ): CoalesceResult {
        if (text.isEmpty()) return CoalesceResult.CommitNow("", flushedPending = false)
        val window = intervalMs
        if (window <= 0L) {
            val hadPending = pending.isNotEmpty()
            val priorAnchorOffset = this.anchorOffset
            val priorAnchorText = this.anchorText
            val committed = if (hadPending) {
                pending.append(text)
                pending.toString().also {
                    pending.setLength(0)
                    clearAnchor()
                }
            } else {
                clearAnchor()
                text.toString()
            }
            return CoalesceResult.CommitNow(
                text = committed,
                flushedPending = hadPending,
                anchorOffset = if (hadPending) priorAnchorOffset else null,
                anchorText = if (hadPending) priorAnchorText else null,
            )
        }
        val now = clockMs()
        val last = lastCommitMs
        val elapsed = if (last == null) Long.MAX_VALUE else (now - last).coerceAtLeast(0L)
        if (elapsed >= window) {
            val hadPending = pending.isNotEmpty()
            val priorAnchorOffset = this.anchorOffset
            val priorAnchorText = this.anchorText
            val committed = if (hadPending) {
                pending.append(text)
                pending.toString().also {
                    pending.setLength(0)
                    clearAnchor()
                }
            } else {
                clearAnchor()
                text.toString()
            }
            lastCommitMs = now
            return CoalesceResult.CommitNow(
                text = committed,
                flushedPending = hadPending,
                anchorOffset = if (hadPending) priorAnchorOffset else null,
                anchorText = if (hadPending) priorAnchorText else null,
            )
        }
        val needsTimer = pending.isEmpty()
        if (needsTimer) {
            this.anchorOffset = anchorOffset
            this.anchorText = anchorText
        }
        pending.append(text)
        val remainingMs = (window - elapsed).coerceAtLeast(1L)
        return CoalesceResult.Buffered(delayMs = remainingMs, needsTimer = needsTimer)
    }

    /** Drains buffered text when the trailing timer fires and opens a fresh throttle window from now. */
    fun onTimerExpired(): FlushedTypingBuffer? {
        if (pending.isEmpty()) {
            clearAnchor()
            return null
        }
        val flushed = FlushedTypingBuffer(
            text = pending.toString(),
            anchorOffset = anchorOffset,
            anchorText = anchorText,
        )
        pending.setLength(0)
        clearAnchor()
        lastCommitMs = clockMs()
        return flushed
    }

    /**
     * Drains any buffered text immediately. When [resetWindow] is true (structural, navigation,
     * IME, or lifecycle flush), the next plain character will commit immediately on the leading edge.
     */
    fun flush(resetWindow: Boolean = true): FlushedTypingBuffer? {
        if (resetWindow) lastCommitMs = null
        if (pending.isEmpty()) {
            clearAnchor()
            return null
        }
        val flushed = FlushedTypingBuffer(
            text = pending.toString(),
            anchorOffset = anchorOffset,
            anchorText = anchorText,
        )
        pending.setLength(0)
        clearAnchor()
        return flushed
    }

    /** Discards buffered text without committing (e.g. when external SetText replaces the buffer). */
    fun discard(resetWindow: Boolean = true) {
        pending.setLength(0)
        clearAnchor()
        if (resetWindow) lastCommitMs = null
    }

    fun resetWindow() {
        lastCommitMs = null
    }

    private fun clearAnchor() {
        anchorOffset = null
        anchorText = null
    }
}

/**
 * Adjusts [selection] after inserting [insertedLength] UTF-16 characters at [anchor] in the buffer.
 * Endpoints `<= anchor` stay at their original positions; endpoints `> anchor` shift by `+insertedLength`,
 * clamped to `0..newLength`. Preserves selection direction.
 */
internal fun adjustSelectionAfterAnchorInsert(
    selection: TextRange,
    anchor: Int,
    insertedLength: Int,
    newLength: Int,
): TextRange {
    val max = newLength.coerceAtLeast(0)
    val delta = insertedLength.coerceAtLeast(0)
    fun adjust(offset: Int): Int =
        (if (offset > anchor) offset + delta else offset).coerceIn(0, max)
    return TextRange(adjust(selection.start), adjust(selection.end))
}

/**
 * Computes the effective `TextUtils.CAP_MODE_*` bitmask for `InputConnection.getCursorCapsMode`
 * based on requested modes and `EditorInfo.inputType`.
 */
internal fun effectiveCursorCapsModes(reqModes: Int, inputType: Int): Int {
    if ((inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return 0
    val capMask = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
        InputType.TYPE_TEXT_FLAG_CAP_WORDS or
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    return reqModes and inputType and capMask
}

private const val COMBINING_ACCENT_MASK: Int = Int.MIN_VALUE // KeyCharacterMap.COMBINING_ACCENT

internal fun isDeadKeyUnicode(unicodeChar: Int): Boolean =
    (unicodeChar and COMBINING_ACCENT_MASK) != 0

/**
 * Returns true when [text] consists exclusively of plain printable Unicode code points that are safe
 * to coalesce (no newlines, control characters, lone surrogates, or autocomplete triggers `[`, `#`, `/`).
 */
internal fun isThrottleablePlainText(text: CharSequence): Boolean {
    if (text.isEmpty()) return false
    var i = 0
    while (i < text.length) {
        val codePoint = Character.codePointAt(text, i)
        if (codePoint == '['.code || codePoint == '#'.code || codePoint == '/'.code) return false
        if (Character.isISOControl(codePoint)) return false
        if (codePoint == 0x2028 || codePoint == 0x2029) return false
        if (Character.getType(codePoint) == Character.SURROGATE.toInt()) return false
        i += Character.charCount(codePoint)
    }
    return true
}

/** Extracts plain printable text from a direct hardware KeyDown, or null if the key must pass through / flush. */
internal fun extractThrottleableKeyText(
    unicodeChar: Int,
    ctrl: Boolean,
    alt: Boolean,
    meta: Boolean,
): String? {
    if (ctrl || alt || meta) return null
    if (unicodeChar == 0 || isDeadKeyUnicode(unicodeChar)) return null
    if (!Character.isValidCodePoint(unicodeChar)) return null
    val text = String(Character.toChars(unicodeChar))
    return text.takeIf(::isThrottleablePlainText)
}

/** Bare modifier / lock keys should not prematurely flush a typing burst (e.g. pressing Shift for a capital letter). */
internal fun isBareModifierKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_SHIFT_LEFT,
    KeyEvent.KEYCODE_SHIFT_RIGHT,
    KeyEvent.KEYCODE_CTRL_LEFT,
    KeyEvent.KEYCODE_CTRL_RIGHT,
    KeyEvent.KEYCODE_ALT_LEFT,
    KeyEvent.KEYCODE_ALT_RIGHT,
    KeyEvent.KEYCODE_META_LEFT,
    KeyEvent.KEYCODE_META_RIGHT,
    KeyEvent.KEYCODE_CAPS_LOCK,
    KeyEvent.KEYCODE_NUM_LOCK,
    KeyEvent.KEYCODE_SCROLL_LOCK,
    KeyEvent.KEYCODE_FUNCTION,
    KeyEvent.KEYCODE_SYM -> true
    else -> false
}

/** Virtual `InputConnection.getTextBeforeCursor` projection including buffered [pending] text without flushing. */
internal fun virtualTextBeforeCursor(
    baseText: CharSequence,
    baseCaret: Int,
    pending: String,
    maxChars: Int,
): String? {
    if (maxChars < 0) return null
    if (maxChars == 0) return ""
    val caret = baseCaret.coerceIn(0, baseText.length)
    if (maxChars <= pending.length) {
        return pending.substring(pending.length - maxChars)
    }
    val fromBase = minOf(caret, maxChars - pending.length)
    return buildString(fromBase + pending.length) {
        append(baseText, caret - fromBase, caret)
        append(pending)
    }
}

internal data class VirtualSurroundingText(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val offset: Int,
)

/** Virtual `InputConnection.getSurroundingText` projection including buffered [pending] text without flushing. */
internal fun virtualSurroundingText(
    baseText: CharSequence,
    baseCaret: Int,
    pending: String,
    beforeLength: Int,
    afterLength: Int,
): VirtualSurroundingText? {
    if (beforeLength < 0 || afterLength < 0) return null
    val caret = baseCaret.coerceIn(0, baseText.length)
    val virtualCaret = caret + pending.length
    val before = virtualTextBeforeCursor(baseText, caret, pending, beforeLength) ?: return null
    val afterCount = minOf(afterLength, baseText.length - caret)
    val combined = buildString(before.length + afterCount) {
        append(before)
        append(baseText, caret, caret + afterCount)
    }
    val selectionOffset = before.length
    return VirtualSurroundingText(
        text = combined,
        selectionStart = selectionOffset,
        selectionEnd = selectionOffset,
        offset = virtualCaret - selectionOffset,
    )
}

internal data class VirtualExtractedText(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val singleLine: Boolean,
)

/** Virtual `InputConnection.getExtractedText` projection including buffered [pending] text without flushing. */
internal fun virtualExtractedText(
    baseText: CharSequence,
    baseCaret: Int,
    pending: String,
): VirtualExtractedText {
    val caret = baseCaret.coerceIn(0, baseText.length)
    val fullText = buildString(baseText.length + pending.length) {
        append(baseText, 0, caret)
        append(pending)
        append(baseText, caret, baseText.length)
    }
    val virtualCaret = caret + pending.length
    return VirtualExtractedText(
        text = fullText,
        selectionStart = virtualCaret,
        selectionEnd = virtualCaret,
        singleLine = !fullText.contains('\n'),
    )
}
