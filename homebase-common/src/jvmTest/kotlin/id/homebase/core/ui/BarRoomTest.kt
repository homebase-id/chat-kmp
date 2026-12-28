package id.homebase.core.ui

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class BarRoomTest {
    private val portrait = IntSize(375, 667)
    private val landscape = IntSize(667, 375)
    private val bar = IntRect(0, 20, 0, 0)
    private val none = IntRect.Zero

    @Test
    fun theRoomStaysWhileTheBarsAreAwayAndUntilTheyAreBack() {
        val room = BarRoom()
        assertEquals(bar, room.at(bar, portrait, hidden = false))
        assertEquals(bar, room.at(none, portrait, hidden = true))
        assertEquals(bar, room.at(none, portrait, hidden = false))
        assertEquals(bar, room.at(bar, portrait, hidden = false))
    }

    @Test
    fun aTurnWithTheBarsShowingFollowsTheSafeAreaEvenWhenItComesAfterTheNewSize() {
        val room = BarRoom()
        room.at(bar, portrait, hidden = false)
        room.at(bar, landscape, hidden = false)
        assertEquals(none, room.at(none, landscape, hidden = false))
    }

    @Test
    fun aTurnWithTheBarsAwayFollowsTheSafeArea() {
        val room = BarRoom()
        room.at(bar, portrait, hidden = false)
        room.at(none, portrait, hidden = true)
        assertEquals(none, room.at(none, landscape, hidden = true))
        assertEquals(none, room.at(none, landscape, hidden = false))
        assertEquals(bar, room.at(bar, portrait, hidden = false))
    }
}
