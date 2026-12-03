package id.homebase.api.video

/**
 * Cheap read-only metadata queries over a video file, behind an interface so
 * callers (e.g. [VideoPayloadProcessor]) can be unit-tested with a fake.
 *
 * Only the probes with a real common-code consumer live here. `getRotationFromFile`
 * is deliberately *not* exposed — it has no common caller and is used only inside
 * the per-platform compress actuals to feed [FfmpegCompressPlanner]; it stays on
 * [FFmpegUtils].
 *
 * Each platform's is [platformVideoProber], reached through [VideoCompressionService].
 *
 * Named `VideoProber` (the actor) rather than `VideoProbe` to avoid colliding with the
 * web-only `FFmpegBridge.VideoProbe` probe-*result* data class on the wasmJs target (both
 * would land at the same FQN in the commonMain + wasmJsMain compilation).
 */
interface VideoProber {
    /** Duration of [inputPath] in milliseconds, or a non-positive value if unknown. */
    suspend fun getDurationMs(inputPath: String): Long

    /**
     * Version reported by the underlying ffmpeg (e.g. "n6.0", "6.1.1"), or null if
     * it could not be determined.
     */
    suspend fun getFfmpegVersion(): String?

    /**
     * Whether [contentType] is a video this platform can compress, decided from the type alone so a failed read can't
     * change the answer. False for anything not `video/`, and for videos the platform can't open (MKV and WebM on
     * iOS), which are sent as plain files (UPLOADS.md 3.1).
     */
    fun canRead(contentType: String): Boolean
}
