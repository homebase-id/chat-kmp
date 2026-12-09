package id.homebase.core.audio

import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.readBytes
import kotlin.math.abs

class WebWaveFormGenerator : AudioWaveFormGenerator {
    override suspend fun generateWaveForm(file: PlatformFile): AudioFileInfo = pcm16MonoWavWaveform(file.readBytes())

    override fun saveWaveformToPng(amplitudes: FloatArray, width: Int, height: Int): ByteArray =
        skiaWaveformPng(amplitudes, width, height)
}

/** Reads only what [pcm16MonoWav] writes. */
internal fun pcm16MonoWavWaveform(wav: ByteArray): AudioFileInfo {
    fun littleEndian(at: Int, bytes: Int): Int {
        var value = 0
        repeat(bytes) { value = value or ((wav[at + it].toInt() and 0xFF) shl (8 * it)) }
        return value
    }
    val sampleRate = littleEndian(24, 4)
    val samples = (wav.size - WAV_HEADER_BYTES) / 2
    require(samples > 0) { "The recording is empty" }
    val bars = AudioWaveFormGenerator.BAR_COUNT
    val sums = LongArray(bars)
    val counts = IntArray(bars)
    for (i in 0 until samples) {
        val bar = (i.toLong() * bars / samples).toInt()
        sums[bar] += abs(littleEndian(WAV_HEADER_BYTES + i * 2, 2).toShort().toInt()).toLong()
        counts[bar]++
    }
    val means = FloatArray(bars) { if (counts[it] == 0) 0f else sums[it].toFloat() / counts[it] }
    val max = means.max()
    val waveform = ByteArray(bars) { if (max > 0f) (255 * means[it] / max).toInt().toByte() else 0 }
    return AudioFileInfo(samples * 1_000_000L / sampleRate, waveform)
}
