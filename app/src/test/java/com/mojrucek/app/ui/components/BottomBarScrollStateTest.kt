package com.mojrucek.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class BottomBarScrollStateTest {
    private fun state(max: Float = 100f) = BottomBarScrollState().apply { maxOffset = max }

    @Test fun scrollingDown_slidesTheBarAway_butNeverFurtherThanItsHeight() {
        val s = state()
        s.onScroll(-30f); assertEquals(30f, s.offset, 0f)
        s.onScroll(-500f); assertEquals(100f, s.offset, 0f)
    }

    @Test fun scrollingBackUpALittle_bringsItBack() {
        val s = state()
        s.onScroll(-500f)
        s.onScroll(60f); assertEquals(40f, s.offset, 0f)
        s.onScroll(500f); assertEquals(0f, s.offset, 0f)
    }

    @Test fun neverBelowTheScreenBottomEdge_whenAlreadyVisible() {
        val s = state()
        s.onScroll(80f); assertEquals(0f, s.offset, 0f)
    }

    @Test fun unknownHeight_keepsTheBarInPlace() {
        val s = state(0f)
        s.onScroll(-200f); assertEquals(0f, s.offset, 0f)
    }

    @Test fun whenScrollingStops_theBarRestsFullyShownOrFullyHidden() {
        val s = state()
        s.onScroll(-20f); assertEquals("a tiny nudge down does not hide it", 0f, s.restingOffset(), 0f)
        s.onScroll(-40f); assertEquals(100f, s.restingOffset(), 0f)
        s.onScroll(60f); assertEquals("a real scroll back up shows it", 0f, s.restingOffset(), 0f)
        s.onScroll(-50f); assertEquals("and scrolling down hides it again", 100f, s.restingOffset(), 0f)
        s.moveTo(250f); assertEquals("never below the screen edge", 100f, s.offset, 0f)
        s.moveTo(-5f); assertEquals(0f, s.offset, 0f)
    }

    @Test fun aFingerWobbleAtTheEndOfAPageDoesNotBringTheBarBack() {
        val s = state()
        s.onScroll(-500f)
        // pulling down at the end of a short page: small upward twitches between the downward movement
        repeat(30) { s.onScroll(-30f); s.onScroll(8f); s.onScroll(-25f); s.onScroll(12f) }
        assertEquals(100f, s.offset, 0f)
        assertEquals(100f, s.restingOffset(), 0f)
    }

    @Test fun aSmallUpwardMoveWhileHiddenIsIgnored_aRealOneIsNot() {
        val s = state()
        s.onScroll(-500f)
        s.onScroll(20f); s.onScroll(20f)
        assertEquals("40 px up is still within the wobble", 100f, s.offset, 0f)
        assertEquals(100f, s.restingOffset(), 0f)
        s.onScroll(20f)
        assertEquals("60 px up in a row is a decision: from there the bar follows", 80f, s.offset, 0f)
        assertEquals(0f, s.restingOffset(), 0f)
    }

    @Test fun aDownwardWobbleWhileTheBarComesBackDoesNotHideItAgain() {
        val s = state()
        s.onScroll(-500f)
        s.onScroll(60f)
        s.onScroll(-10f); s.onScroll(-10f)
        assertEquals(40f, s.offset, 0f)
        assertEquals(0f, s.restingOffset(), 0f)
    }

    @Test fun movingTheSameWayAgainClearsTheCountOfTheOtherWay() {
        val s = state()
        s.onScroll(-500f)
        s.onScroll(30f)          // 30 up: not enough
        s.onScroll(-10f)         // down again: the 30 is forgotten
        s.onScroll(30f)          // another 30 up: still not enough in a row
        assertEquals(100f, s.restingOffset(), 0f)
        s.onScroll(30f)          // 60 in a row
        assertEquals(0f, s.restingOffset(), 0f)
    }

    @Test fun reset_showsTheBar() {
        val s = state()
        s.onScroll(-70f); s.reset(); assertEquals(0f, s.offset, 0f)
    }
}
