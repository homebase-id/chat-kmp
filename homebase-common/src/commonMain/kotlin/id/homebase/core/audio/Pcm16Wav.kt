package id.homebase.core.audio

import kotlin.math.abs

private const val WAV_HEADER_BYTES = 44

/** Wraps little-endian 16-bit mono [pcm] in a 44-byte WAV header. */
fun pcm16MonoWav(pcm: ByteArray, sampleRate: Int): ByteArray {
    val wav = ByteArray(WAV_HEADER_BYTES + pcm.size)
    fun ascii(at: Int, text: String) = text.forEachIndexed { i, c -> wav[at + i] = c.code.toByte() }
    fun littleEndian(at: Int, value: Int, bytes: Int) = repeat(bytes) { wav[at + it] = (value shr (8 * it)).toByte() }
    ascii(0, "RIFF")
    littleEndian(4, 36 + pcm.size, 4)
    ascii(8, "WAVEfmt ")
    littleEndian(16, 16, 4)
    littleEndian(20, 1, 2)
    littleEndian(22, 1, 2)
    littleEndian(24, sampleRate, 4)
    littleEndian(28, sampleRate * 2, 4)
    littleEndian(32, 2, 2)
    littleEndian(34, 16, 2)
    ascii(36, "data")
    littleEndian(40, pcm.size, 4)
    pcm.copyInto(wav, WAV_HEADER_BYTES)
    return wav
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
