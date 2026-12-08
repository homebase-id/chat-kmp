package id.homebase.chat.widget.video

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MotionClipWebTest {
    @Test
    fun aFetchedClipPlaysToItsEnd() = runComposeUiTest {
        val events = mutableListOf<String>()
        setContent { Clip({ tinyClipUrl() }, events) }
        awaitRealTime { "ended" in events || "error" in events }
        assertEquals(listOf("firstFrame", "ended"), events)
    }

    @Test
    fun itsUrlIsRevokedWhenItLeaves() = runComposeUiTest {
        val events = mutableListOf<String>()
        var url: String? = null
        var shown by mutableStateOf(true)
        setContent { if (shown) Clip({ tinyClipUrl().also { url = it } }, events) }
        awaitRealTime { "firstFrame" in events || "error" in events }
        val playing = assertNotNull(url)
        assertFalse(isRevoked(playing).await<JsBoolean>().toBoolean(), "revoked while it plays")
        shown = false
        awaitIdle()
        assertTrue(isRevoked(playing).await<JsBoolean>().toBoolean())
    }

    @Test
    fun itStartsFromTheClipsFirstFrameHoweverLateItsBoxIsSized() = runComposeUiTest {
        val events = mutableListOf<String>()
        var side by mutableStateOf(0.dp)
        var firstShownAt = -1.0
        captureNextVideo()
        setContent { Clip({ tinyClipUrl() }, events, Modifier.size(side), onFirstFrame = { firstShownAt = capturedVideoTime() }) }
        awaitRealTime { capturedVideoLoaded() }
        awaitRealTime(timeoutMs = 300) { false }
        side = 24.dp
        awaitRealTime { "firstFrame" in events || "error" in events }
        assertEquals(listOf("firstFrame"), events)
        assertTrue(firstShownAt in 0.0..<0.1, "the first frame shown is at ${firstShownAt}s, not the clip's first")
    }

    @Test
    fun pixelsThatCantBeAllocatedStopTheClip() = runTest {
        val decoder = fakeDecoder()
        ClipFrames().also { it.decoder = decoder }.resize(IntSize(1 shl 20, 1 shl 20))
        assertNotNull(failure(decoder), "the clip waits for pixels that never come")

        val playing = fakeDecoder()
        val clip = ClipFrames().also { it.decoder = playing }
        clip.resize(IntSize(3, 2))
        clip.resize(IntSize(1 shl 20, 1 shl 20))
        assertNull(failure(playing), "a clip with pixels stopped when a bigger size couldn't be had")
    }

    @Test
    fun aPauseTheAppDidNotAskForHandsBackToTheStill() = runComposeUiTest {
        val events = mutableListOf<String>()
        captureNextVideo()
        setContent { Clip({ tinyClipUrl() }, events) }
        awaitRealTime { "firstFrame" in events || "error" in events }
        assertEquals(listOf("firstFrame"), events)
        pauseCapturedVideo()
        awaitRealTime(timeoutMs = 1_000) { events.size > 1 }
        assertEquals(listOf("firstFrame", "error"), events)
    }

    @Test
    fun closingDuringAResizeFreesEverything() = runTest {
        val decoder = fakeDecoder()
        val clip = ClipFrames().also { it.decoder = decoder }
        clip.resize(IntSize(3, 2))
        clip.onFrame(this) {}
        assertNotNull(clip.image)
        val resizing = launch(start = CoroutineStart.UNDISPATCHED) { clip.resize(IntSize(4, 4)) }
        assertTrue(resizing.isActive, "the resize didn't suspend, so close can't land inside it")
        clip.close()
        resizing.join()
        assertNull(clip.image, "the frame outlived close")
        assertEquals(3, targetWidth(decoder), "the closed clip handed its decoder new pixels")
    }
}

@Composable
private fun Clip(
    fetch: suspend () -> String?,
    events: MutableList<String>,
    modifier: Modifier = Modifier.size(32.dp, 24.dp),
    onFirstFrame: () -> Unit = {},
) = MotionClipFromBlobUrl(
    key = Unit,
    fetch = fetch,
    modifier = modifier,
    onFirstFrame = { onFirstFrame(); events += "firstFrame" },
    onEnded = { events += "ended" },
    onError = { events += "error" },
)

@OptIn(ExperimentalTestApi::class)
private suspend fun ComposeUiTest.awaitRealTime(timeoutMs: Int = 10_000, until: () -> Boolean) {
    var waited = 0
    while (!until() && waited < timeoutMs) {
        sleep(20).await<JsAny?>()
        awaitIdle()
        waited += 20
    }
}

private fun sleep(ms: Int): Promise<JsAny?> = js("new Promise(function (r) { setTimeout(r, ms); })")

// 32x24 H.264, ten frames over one second.
private fun tinyClipUrl(): String = js(
    """URL.createObjectURL(new Blob([Uint8Array.from(atob('AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAMmbW9vdgAAAGxtdmhkAAAAAAAAAAAAAAAAAAAD6AAAA+gAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAnV0cmFrAAAAXHRraGQAAAADAAAAAAAAAAAAAAABAAAAAAAAA+gAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAAAABAAAAAACAAAAAYAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAAPoAAAAAAABAAAAAAHtbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAAoAAAAKABVxAAAAAAALWhkbHIAAAAAAAAAAHZpZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAABmG1pbmYAAAAUdm1oZAAAAAEAAAAAAAAAAAAAACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAVhzdGJsAAAAuHN0c2QAAAAAAAAAAQAAAKhhdmMxAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAACAAGABIAAAASAAAAAAAAAABDExhdmMgbGlieDI2NAAAAAAAAAAAAAAAAAAAAAAAAAAAGP//AAAALmF2Y0MBQsAK/+EAFmdCwArZCX5cBEAAAAMAQAAABQPEiZIBAAVoy4PLIAAAABBwYXNwAAAAAQAAAAEAAAAUYnRydAAAAAAAABcQAAAAAAAAABhzdHRzAAAAAAAAAAEAAAAKAAAEAAAAABRzdHNzAAAAAAAAAAEAAAABAAAAHHN0c2MAAAAAAAAAAQAAAAEAAAAKAAAAAQAAADxzdHN6AAAAAAAAAAAAAAAKAAACjwAAAAoAAAAKAAAACQAAAAkAAAAJAAAACQAAAAkAAAAJAAAACQAAABRzdGNvAAAAAAAAAAEAAANWAAAAPXVkdGEAAAA1bWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAAAAAAAAAAAAAIaWxzdAAAAAhmcmVlAAAC6m1kYXQAAAJxBgX//23cRem95tlIt5Ys2CDZI+7veDI2NCAtIGNvcmUgMTY0IHIzMTA4IDMxZTE5ZjkgLSBILjI2NC9NUEVHLTQgQVZDIGNvZGVjIC0gQ29weWxlZnQgMjAwMy0yMDIzIC0gaHR0cDovL3d3dy52aWRlb2xhbi5vcmcveDI2NC5odG1sIC0gb3B0aW9uczogY2FiYWM9MCByZWY9MyBkZWJsb2NrPTE6MDowIGFuYWx5c2U9MHgxOjB4MTExIG1lPWhleCBzdWJtZT03IHBzeT0xIHBzeV9yZD0xLjAwOjAuMDAgbWl4ZWRfcmVmPTEgbWVfcmFuZ2U9MTYgY2hyb21hX21lPTEgdHJlbGxpcz0xIDh4OGRjdD0wIGNxbT0wIGRlYWR6b25lPTIxLDExIGZhc3RfcHNraXA9MSBjaHJvbWFfcXBfb2Zmc2V0PS0yIHRocmVhZHM9MSBsb29rYWhlYWRfdGhyZWFkcz0xIHNsaWNlZF90aHJlYWRzPTAgbnI9MCBkZWNpbWF0ZT0xIGludGVybGFjZWQ9MCBibHVyYXlfY29tcGF0PTAgY29uc3RyYWluZWRfaW50cmE9MCBiZnJhbWVzPTAgd2VpZ2h0cD0wIGtleWludD0yNTAga2V5aW50X21pbj0xMCBzY2VuZWN1dD00MCBpbnRyYV9yZWZyZXNoPTAgcmNfbG9va2FoZWFkPTQwIHJjPWNyZiBtYnRyZWU9MSBjcmY9MjMuMCBxY29tcD0wLjYwIHFwbWluPTAgcXBtYXg9NjkgcXBzdGVwPTQgaXBfcmF0aW89MS40MCBhcT0xOjEuMDAAgAAAABZliIQP8RigACb7HAAEcGOAAKuUnXXgAAAABkGaOB/lgAAAAAZBmlQH+WAAAAAFQZpgP8sAAAAFQZqAP8sAAAAFQZqgP8sAAAAFQZrAP8sAAAAFQZrgP8sAAAAFQZsAO8sAAAAFQZsgN8s='), function (c) { return c.charCodeAt(0); })], { type: 'video/mp4' }))"""
)

private fun isRevoked(url: String): Promise<JsBoolean> =
    js("fetch(url).then(function () { return false; }, function () { return true; })")

private fun captureNextVideo(): Unit = js(
    """{
        var request = HTMLVideoElement.prototype.requestVideoFrameCallback;
        HTMLVideoElement.prototype.requestVideoFrameCallback = function () {
            HTMLVideoElement.prototype.requestVideoFrameCallback = request;
            globalThis.__capturedVideo = this;
            return request.apply(this, arguments);
        };
    }"""
)

private fun capturedVideoLoaded(): Boolean = js("!!globalThis.__capturedVideo && globalThis.__capturedVideo.readyState >= 2")

private fun capturedVideoTime(): Double = js("globalThis.__capturedVideo.currentTime")

private fun pauseCapturedVideo(): Unit = js("globalThis.__capturedVideo.pause()")

private fun fakeDecoder(): JsAny = js(
    "({ sink: null, w: 0, h: 0, failed: null, copy: function () {}, start: function () {}, fail: function (r) { this.failed = r; } })"
)

private fun failure(decoder: JsAny): String? = js("decoder.failed")

private fun targetWidth(decoder: JsAny): Int = js("decoder.w")
