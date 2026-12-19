package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** A folder import's timings and throughput, in homebase.log under [TAG], to measure the import on a real folder. */
internal class ImportLog(private val root: String, files: List<ImportFile>, private val clock: TimeSource = TimeSource.Monotonic) : SynchronizedObject() {
    private class Prepared(val kind: String, val bytes: Long, val prepare: Duration)

    private val started = clock.markNow()
    private val listedFiles = files.size
    private val listedBytes = files.sumOf { it.file.sizeBytes }
    private var readFiles = 0
    private var readBytes = 0L
    private var reading = Duration.ZERO
    private var alreadyThere = 0
    private val prepared = mutableListOf<Prepared>()
    private class Underway(val since: TimeMark, val file: DroppedFile)

    private val handedOffAt = mutableMapOf<Uuid, Underway>()
    private var sentFiles = 0
    private var sentBytes = 0L
    private var failedFiles = 0
    private var gaveWay = 0
    private var pausedForUser = Duration.ZERO
    private var pauses = 0
    // Every worker waits out the same send: a pause counts once, from where the last one ended.
    private var pausedUntil = Duration.ZERO
    private var lastSentBytes = 0L
    private var lastReport = started

    fun listed() = Logger.i(tag = TAG) { "start $root: $listedFiles files, ${mb(listedBytes)}" }

    fun read(bytes: Long, took: Duration) = synchronized(this) {
        readFiles++
        readBytes += bytes
        reading += took
    }

    fun alreadyThere(files: Int) = synchronized(this) { alreadyThere += files }

    fun pausedForUser(took: Duration, name: String) {
        val counted = synchronized(this) {
            val end = started.elapsedNow()
            val start = end - took
            val from = maxOf(start, pausedUntil)
            val new = end - from
            if (new < 1.milliseconds) return
            if (from == start) pauses++
            pausedUntil = end
            pausedForUser += new
            new
        }
        Logger.i(tag = TAG) { "paused ${ms(counted)} for the user's send before $name" }
    }

    fun gaveWay(name: String, isVideo: Boolean) {
        synchronized(this) { gaveWay++ }
        Logger.i(tag = TAG) { "${if (isVideo) "video" else "photo"} $name gave way to video work; starting it over" }
    }

    // Before the hand-off: a small photo's verdict can come before the hand-off returns.
    fun preparing(id: Uuid, file: DroppedFile) = synchronized(this) { handedOffAt[id] = Underway(clock.markNow(), file) }

    fun handedOff(id: Uuid, file: DroppedFile, isVideo: Boolean, prepare: Duration, result: Any?) {
        val kind = if (isVideo) "video" else "photo"
        synchronized(this) {
            prepared += Prepared(kind, file.sizeBytes, prepare)
            if (result == HandOffResult.Queued) {
                if (id in handedOffAt) handedOffAt[id] = Underway(clock.markNow(), file)
            } else if (handedOffAt.remove(id) != null) {
                failedFiles++
            }
        }
        Logger.i(tag = TAG) { "prepared $kind ${file.name} (${mb(file.sizeBytes)}) in ${ms(prepare)}: ${result.describe()}" }
    }

    fun verdict(id: Uuid, sent: Boolean) {
        val underway = synchronized(this) { handedOffAt.remove(id) } ?: return
        val upload = underway.since.elapsedNow()
        val bytes = underway.file.sizeBytes
        synchronized(this) {
            if (sent) {
                sentFiles++
                sentBytes += bytes
            } else {
                failedFiles++
            }
        }
        Logger.i(tag = TAG) { "${if (sent) "sent" else "not sent"} ${underway.file.name} (${mb(bytes)}) ${ms(upload)} after its hand-off, ${rate(bytes, upload)}" }
    }

    /** Every [REPORT_EVERY] while it runs: how far along it is, and how fast it has gone since the last report. */
    fun reportIfDue(preparing: Int, waitingForVerdict: Int, usersSendUnderway: Boolean) {
        val line = synchronized(this) {
            val since = lastReport.elapsedNow()
            if (since < REPORT_EVERY) return
            val recent = sentBytes - lastSentBytes
            lastSentBytes = sentBytes
            lastReport = clock.markNow()
            val elapsed = started.elapsedNow()
            "progress after ${ms(elapsed)}: read $readFiles/$listedFiles, already in Photos $alreadyThere, sent $sentFiles " +
                "(${mb(sentBytes)}), failed $failedFiles; ${rate(recent, since)} lately, ${rate(sentBytes, elapsed)} overall, " +
                "${perMinute(sentFiles, elapsed)} files/min; preparing $preparing, with the Outbox $waitingForVerdict, " +
                "user's send underway $usersSendUnderway"
        }
        Logger.i(tag = TAG) { line }
    }

    fun finished(outcome: FolderImportOutcome.Ran) {
        val summary = synchronized(this) {
            val elapsed = started.elapsedNow()
            buildString {
                append("finished $root in ${ms(elapsed)}: moved ${outcome.moved}, sent $sentFiles (${mb(sentBytes)}), ")
                append("already in Photos $alreadyThere, uploading ${outcome.uploading}, failed ${outcome.failed}, kept ${outcome.notMedia}; ")
                append("${rate(sentBytes, elapsed)} and ${perMinute(sentFiles, elapsed)} files/min overall; ")
                append("read $readFiles (${mb(readBytes)}) in ${ms(reading)} of reading, ${rate(readBytes, reading)}; ")
                append("waited ${ms(pausedForUser)} over $pauses pauses for the user's sends; gave way $gaveWay times")
                for ((group, items) in prepared.groupBy { "${it.kind} ${bucket(it.bytes)}" }.entries.sortedBy { it.key }.map { it.key to it.value }) {
                    val times = items.map { it.prepare }.sorted()
                    append("\n  prepare $group: ${items.size} files, median ${ms(times[times.size / 2])}, ")
                    append("p90 ${ms(times[(times.size * 9 / 10).coerceAtMost(times.size - 1)])}, max ${ms(times.last())}, ")
                    append(rate(items.sumOf { it.bytes }, times.fold(Duration.ZERO) { a, b -> a + b }))
                }
            }
        }
        Logger.i(tag = TAG) { summary }
    }

    private fun Any?.describe() = when (this) {
        HandOffResult.Queued -> "queued"
        null -> "nothing to send"
        else -> toString()
    }

    companion object {
        const val TAG = "FolderImportLog"
        val REPORT_EVERY = 30_000.milliseconds

        private fun mb(bytes: Long) = "${(bytes / 100_000L) / 10.0} MB"
        private fun ms(d: Duration) = if (d < 10_000.milliseconds) "${d.inWholeMilliseconds} ms" else "${(d.inWholeMilliseconds / 100) / 10.0} s"
        private fun rate(bytes: Long, over: Duration): String {
            val seconds = over.inWholeMilliseconds / 1000.0
            return if (seconds <= 0.0) "- MB/s" else "${((bytes / 1_000_000.0 / seconds) * 10).roundToInt() / 10.0} MB/s"
        }
        private fun perMinute(files: Int, over: Duration): String {
            val minutes = over.inWholeMilliseconds / 60_000.0
            return if (minutes <= 0.0) "-" else "${((files / minutes) * 10).roundToInt() / 10.0}"
        }
        private fun bucket(bytes: Long) = when {
            bytes < 1_000_000 -> "a: under 1 MB"
            bytes < 5_000_000 -> "b: 1-5 MB"
            bytes < 20_000_000 -> "c: 5-20 MB"
            bytes < 100_000_000 -> "d: 20-100 MB"
            bytes < 1_000_000_000 -> "e: 100 MB-1 GB"
            else -> "f: over 1 GB"
        }
    }
}
