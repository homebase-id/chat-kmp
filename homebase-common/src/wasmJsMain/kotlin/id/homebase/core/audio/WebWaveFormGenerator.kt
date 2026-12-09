package id.homebase.core.audio

import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.readBytes

class WebWaveFormGenerator : AudioWaveFormGenerator {
    override suspend fun generateWaveForm(file: PlatformFile): AudioFileInfo = pcm16MonoWavWaveform(file.readBytes())

    override fun saveWaveformToPng(amplitudes: FloatArray, width: Int, height: Int): ByteArray =
        skiaWaveformPng(amplitudes, width, height)
}
