package id.homebase.core.ui.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute

/** Link names for the mini apps, e.g. the web app's `#filesync`. Each slug is its route's `@SerialName`. */
enum class AppLink(val slug: String, val route: Route) {
    Chat("conversation", Route.ChatList),
    Feed("feed", Route.Feed),
    Vault("vault", Route.Vault),
    WebDrop("webdrop", Route.WebDrop),
    Homepage("homepage", Route.Homepage),
    Filesync("filesync", Route.Filesync),
    Photobase("photobase", Route.Photobase),
    Location("location", Route.Location),
    Contacts("contactbook", Route.ContactBook),
    Email("email", Route.Email),
    Home("home", Route.Home),
    Settings("settings", Route.Settings);

    companion object {
        fun fromSlug(text: String): AppLink? {
            val slug = text.trimStart('#', '/').trimEnd('/')
            for (link in entries) {
                if (link.slug.equals(slug, ignoreCase = true)) return link
            }
            return null
        }

        /** The app the user is in, so its sub-screens keep its link. */
        fun forBackStack(stack: List<NavBackStackEntry>): AppLink? =
            stack.asReversed().firstNotNullOfOrNull { e -> entries.firstOrNull { e.destination.hasRoute(it.route::class) } }
    }
}
