package id.homebase.core.audio

import id.homebase.api.file.readWebFileBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// Karma's Chrome answers getUserMedia with its fake microphone (karma.config.d/02-fake-microphone.js).
class WebAudioRecorderTest {
    @Test
    fun recordsTheMicrophoneToAWavTheWaveformReads() = runTest {
        val recorder = WebAudioRecorder()
        val path = withContext(Dispatchers.Default) {
            recorder.startRecording("/test/recording.wav")
            delay(1500)
            recorder.stopRecording()
        }

        assertEquals("/test/recording.wav", path)
        val wav = assertNotNull(readWebFileBytes(assertNotNull(path)))
        assertEquals("RIFF", wav.decodeToString(0, 4))
        assertEquals("WAVE", wav.decodeToString(8, 12))
        val info = pcm16MonoWavWaveform(wav)
        assertTrue(info.getDuration() in 0.75.seconds..2.seconds, "${info.getDuration()}")
        assertTrue(info.waveForm.any { it > 0f }, "the fake microphone's beeps are missing")
    }

    @Test
    fun stoppingWithoutStartingRecordsNothing() {
        assertNull(WebAudioRecorder().stopRecording())
    }

    @Test
    fun waveformAndDurationOfAKnownSignal() {
        val sampleRate = 8000
        val pcm = ByteArray(sampleRate * 2)
        for (at in sampleRate until pcm.size step 2) {
            pcm[at] = 0xFF.toByte()
            pcm[at + 1] = 0x7F
        }

        val info = pcm16MonoWavWaveform(pcm16MonoWav(pcm, sampleRate))

        assertEquals(1.seconds, info.getDuration())
        assertEquals(AudioWaveFormGenerator.BAR_COUNT, info.waveForm.size)
        assertEquals(0f, info.waveForm.first())
        assertEquals(1f, info.waveForm.last())
    }
}
