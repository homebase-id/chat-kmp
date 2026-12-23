package id.homebase.core.ui.navigation

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteSerializerLookupTest {
    @Test
    fun everyObjectRouteHasACompanionFieldHoldingItself() {
        val objectRoutes = Route::class.java.declaredClasses.filter { route ->
            route.declaredFields.any { it.name == "INSTANCE" && Modifier.isStatic(it.modifiers) }
        }
        assertTrue(Route.ChatList::class.java in objectRoutes, "reflection found ${objectRoutes.size} object routes")
        val wrong = objectRoutes.filter { route ->
            val companion = route.declaredFields.singleOrNull { it.name == "Companion" && Modifier.isStatic(it.modifiers) }
            companion?.get(null) !== route.getDeclaredField("INSTANCE").get(null)
        }
        assertEquals(emptyList(), wrong.map { it.simpleName }, "add `{ @JvmField internal val Companion = this }` (see Route)")
    }
}
