package id.homebase.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class Pcm16WavTest {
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
