package id.homebase.chat.services.calling

import dev.onvoid.webrtc.media.DeviceChangeListener
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DeviceChangeFanOutTest {
    @Test
    fun aChangeReachesEveryFollowerUntilItStopsFollowing() {
        var listener: DeviceChangeListener? = null
        val fanOut = DeviceChangeFanOut { listener = it }
        var first = 0
        var second = 0
        val followFirst = assertNotNull(fanOut.follow { first++ })
        assertNotNull(fanOut.follow { second++ })
        listener!!.deviceConnected(null)
        followFirst.close()
        listener!!.deviceDisconnected(null)
        assertEquals(1, first)
        assertEquals(2, second)
    }

    @Test
    fun aFollowerThatThrowsDoesNotStopTheOthers() {
        var listener: DeviceChangeListener? = null
        val fanOut = DeviceChangeFanOut { listener = it }
        var reached = 0
        fanOut.follow { error("broken refresh") }
        fanOut.follow { reached++ }
        listener!!.deviceConnected(null)
        assertEquals(1, reached)
    }

    @Test
    fun theSameCallbackFollowedTwiceIsTwoSubscriptions() {
        var listener: DeviceChangeListener? = null
        val fanOut = DeviceChangeFanOut { listener = it }
        var calls = 0
        val callback: () -> Unit = { calls++ }
        val one = assertNotNull(fanOut.follow(callback))
        assertNotNull(fanOut.follow(callback))
        one.close()
        listener!!.deviceConnected(null)
        assertEquals(1, calls)
    }

    @Test
    fun aFailedAttachFollowsNothingAndIsTriedAgain() {
        var attempts = 0
        val fanOut = DeviceChangeFanOut { attempts++; if (attempts == 1) throw Error("no PulseAudio") }
        assertNull(fanOut.follow {})
        assertNotNull(fanOut.follow {})
        assertEquals(2, attempts)
    }
}
