package id.homebase.api.share

import platform.Foundation.NSUserDefaults

/** odinId -> display name in the App Group, so the PushKit handler can name a ring before Kotlin has loaded anything. */
object CallerNameStore {
    private const val KEY = "call_caller_names"

    private val defaults get() = NSUserDefaults(suiteName = APP_GROUP_ID)

    fun replace(names: Map<String, String>) = defaults.setObject(names, forKey = KEY)
}
