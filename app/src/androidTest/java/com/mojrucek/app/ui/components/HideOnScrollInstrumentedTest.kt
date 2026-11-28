package com.mojrucek.app.ui.components

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.center
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real nested-scroll chain (a LazyColumn under the connection), driven by simulated fingers. Needs a phone, not the emulator on API 37. */
@RunWith(AndroidJUnit4::class)
class HideOnScrollInstrumentedTest {

    @get:Rule val rule = createComposeRule()

    private val state = BottomBarScrollState().apply { maxOffset = 200f }

    private fun showList(rows: Int) {
        rule.setContent {
            LazyColumn(Modifier.height(400.dp).nestedScroll(HideOnScrollConnection(state)).testTag("list")) {
                items((0 until rows).toList()) { Text("Row $it", Modifier.height(50.dp)) }
            }
        }
    }

    @Test fun pullingDownTheListHidesTheBar() {
        showList(rows = 40)
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))
            up()
        }
        rule.waitForIdle()
        assertEquals(200f, state.offset, 0.5f)
    }

    @Test fun aWobbleAtTheEndOfAShortPageKeepsTheBarHidden() {
        showList(rows = 10)                      // only slightly longer than the screen: it ends quickly
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))            // down to the end and beyond
            repeat(12) {                         // the finger twitches back and forth at the end
                moveBy(Offset(0f, -30f)); moveBy(Offset(0f, 9f)); moveBy(Offset(0f, -20f)); moveBy(Offset(0f, 14f))
            }
        }
        rule.waitForIdle()
        assertEquals("still hidden while the finger is down and twitching", 200f, state.offset, 0.5f)
        rule.onNodeWithTag("list").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("and hidden after the finger lifts", 200f, state.offset, 0.5f)
    }

    @Test fun aDeliberateScrollBackUpBringsTheBarBack() {
        showList(rows = 40)
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))
            up()
        }
        rule.waitForIdle()
        assertEquals(200f, state.offset, 0.5f)
        rule.onNodeWithTag("list").performTouchInput {
            down(center)
            moveBy(Offset(0f, 120f))             // a clear drag back up
            up()
        }
        rule.waitForIdle()
        assertEquals("the bar is back", 0f, state.offset, 0.5f)
    }
}
