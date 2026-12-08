package id.homebase.core.ui.screens.feed

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FeedWebReadyTest {

    @Test
    fun readyPollReadsEveryEnginesOne() {
        assertTrue(isJsOne("1"))
        assertTrue(isJsOne("1.0"))
    }

    @Test
    fun readyPollRejectsNotReady() {
        for (result in listOf("0", "0.0", null, "", "undefined", "null")) assertFalse(isJsOne(result), "$result")
    }
}
