package com.logseq.logseq.runtime

import dev.lui.LuiEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LuiDispatchTest {
    @Test
    fun viewportWidthCrossesTheNativeEventBoundary() {
        assertEquals(820L, extensionValue(mapOf("width" to 820)))
        assertEquals(393L, extensionValue(mapOf("width" to 393)))
    }

    @Test
    fun bottomTabIndexCrossesTheNativeEventBoundary() {
        assertEquals(3L, extensionValue(mapOf("index" to 3)))
    }

    @Test
    fun navigationAndChromeEventsFlushPendingEditorInput() {
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Press(1L)))
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "bottom-tab-strip", "select", mapOf("index" to 1))))
        assertFalse(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "bottom-tab-strip", "hover", emptyMap())))
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "native-navigation-stack", "back", mapOf("count" to 1))))
        assertFalse(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "native-navigation-stack", "viewport-changed", mapOf("width" to 600))))
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "sidebar-overlay", "open", emptyMap())))
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "sidebar-overlay", "close", emptyMap())))
        assertTrue(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "native-search-presentation", "present", emptyMap())))
        assertFalse(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "native-search-presentation", "query-changed", mapOf("query" to "abc"))))
        assertFalse(shouldFlushEditorInputBeforeDispatch(LuiEvent.Extension(1L, "outliner-editor", "text-change", emptyMap())))
        assertFalse(shouldFlushEditorInputBeforeDispatch(LuiEvent.VisibleRange(1L, 0, 10)))
    }
}
