package com.localkeep.core.ui.theme

import androidx.compose.ui.graphics.vector.VectorPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LkLeadingFadeAndStarTest {

    @Test
    fun `a scrolled value that outruns its well fades at the left as well`() {
        assertTrue(lkLeadingFadeActive(clipped = true, everFocused = true, focused = false))
    }

    /** The controls: a value that fits, or one never scrolled, has nothing sliced at the left. */
    @Test
    fun `a value that fits or was never focused has no leading fade`() {
        assertFalse(lkLeadingFadeActive(clipped = false, everFocused = true, focused = false))
        assertFalse(lkLeadingFadeActive(clipped = true, everFocused = false, focused = false))
    }

    /**
     * 2026-11-14: while the field holds focus the caret is on screen and the fade is an offscreen
     * layer over the text *and* the caret, so a caret at the start dimmed. Focused means no fade.
     * FAILS WITHOUT THE FIX: the leading fade ignored focus and read true here.
     */
    @Test
    fun `a focused field has no leading fade even when clipped and scrolled`() {
        assertFalse(lkLeadingFadeActive(clipped = true, everFocused = true, focused = true))
    }

    /** The trailing edge, same rule: faded only when clipped and not focused. */
    @Test
    fun `an unfocused clipped value fades at the right`() {
        assertTrue(lkTrailingFadeActive(clipped = true, focused = false))
    }

    @Test
    fun `a focused clipped value has no trailing fade, so the caret at its end is full strength`() {
        assertFalse(lkTrailingFadeActive(clipped = true, focused = true))
    }

    @Test
    fun `a value that fits has no trailing fade focused or not`() {
        assertFalse(lkTrailingFadeActive(clipped = false, focused = false))
        assertFalse(lkTrailingFadeActive(clipped = false, focused = true))
    }

    @Test
    fun `the filled star is solid and the outline star is not`() {
        val outline = LkIcons.Star.root.filterIsInstance<VectorPath>().single()
        val solid = LkIcons.StarFilled.root.filterIsInstance<VectorPath>().single()
        assertNull(outline.fill, "the outline star must stay unfilled")
        assertNotNull(solid.fill, "the favourite-on star must be filled")
        assertEquals(outline.pathData, solid.pathData, "same shape, so the two states read as one glyph")
    }
}
