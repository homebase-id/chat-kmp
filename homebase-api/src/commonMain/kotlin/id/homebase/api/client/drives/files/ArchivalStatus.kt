package id.homebase.api.client.drives.files

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

/** Kept as the server's number: each app names its own values, and one this app doesn't name must survive a write-back. */
@Serializable
@JvmInline
value class ArchivalStatus(val value: Int) {
    // Logs and audit lines grep for the old enum's names.
    override fun toString(): String = when (value) {
        0 -> "None"
        1 -> "Archived"
        2 -> "Removed"
        else -> "ArchivalStatus($value)"
    }

    companion object {
        val None = ArchivalStatus(0)
        val Archived = ArchivalStatus(1)
        val Removed = ArchivalStatus(2)
    }
}
