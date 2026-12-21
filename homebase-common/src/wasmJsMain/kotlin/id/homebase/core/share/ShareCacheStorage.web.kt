package id.homebase.core.share

/**
 * Web implementation of [ShareCacheStorage].
 * Web doesn't support share extensions. This is a no-op implementation.
 */
actual class ShareCacheStorage {

    actual fun writeConversationCache(json: String) {
        // No-op on web
    }

    actual fun readConversationCache(): String? = null

    actual fun clearConversationCache() {
        // No-op on web
    }

    actual fun writeSharedContent(json: String) {
        // No-op on web
    }

    actual fun readSharedContent(): String? = null

    actual fun clearSharedContentDescriptor() {
        // No-op on web
    }

    actual fun clearSharedContent() {
        // No-op on web
    }

    // A real directory, so a share staged in the app (Save to Vault) can be cleaned up like any other.
    actual fun getSharedFilesDirectory(): String = "/tmp/homebase/shared_files"

    actual fun writeGroupAvatar(conversationId: String, imageBytes: ByteArray) {
        // No-op on web
    }
}
