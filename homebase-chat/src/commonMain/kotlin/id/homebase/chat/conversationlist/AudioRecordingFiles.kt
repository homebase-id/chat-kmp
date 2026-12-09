package id.homebase.chat.conversationlist

import io.github.vinceglb.filekit.PlatformFile

/**
 * Platform file helpers for the audio-recording flow. A web PlatformFile wraps a browser File and
 * can't be written after it's made, so the recording is a path until it's finished. On web the
 * paths are in the in-memory filesystem the upload pipeline reads.
 */

/** A `filesDir`-backed path for a new audio recording. */
expect fun newRecordingPath(fileName: String): String

/** Writes [bytes] to a cache file for a generated waveform image. */
expect suspend fun writeWaveformCacheFile(fileName: String, bytes: ByteArray): PlatformFile

expect suspend fun deleteRecording(path: String)
