package id.homebase.core.ui.navigation

import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.serializer
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteSerializerLookupTest {
    private val objectRoutes = Route::class.java.declaredClasses.filter { route ->
        route.declaredFields.any { it.name == "INSTANCE" && Modifier.isStatic(it.modifiers) }
    }

    @Test
    fun everyObjectRouteHasTheFieldTheSerializerLookupAsksForFirst() {
        assertTrue(objectRoutes.size > 50, "found ${objectRoutes.size} object routes")
        val missing = objectRoutes.filter { route ->
            route.declaredFields.none { it.name == "Companion" && Modifier.isStatic(it.modifiers) }
        }
        assertEquals(emptyList(), missing.map { it.simpleName }, "add `{ @JvmField val Companion = this }` (see Route)")
    }

    @OptIn(InternalSerializationApi::class)
    @Test
    fun theLookupStillFindsTheRoutesOwnSerializer() {
        assertEquals("settings", Route.Settings::class.serializer().descriptor.serialName)
    }
}
