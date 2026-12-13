package id.homebase.api.youauth

import io.ktor.http.Url
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class AppRegistrationParamsTest {
    private fun circles(vararg circles: AppCircleDeclaration) =
        AppRegistrationParams("app", "App", "app", emptyList(), circles.toList()).url("frodo.dotyou.cloud", "https://back")
            .let { Json.parseToJsonElement(Url(it).parameters["ac"]!!).jsonArray }

    @Test
    fun aCircleDeclaredWithItsIdCarriesIt() {
        val id = Uuid.parse("8b5383a5-9272-46f8-a666-f4f3fcb7392b")
        val sent = circles(AppCircleDeclaration(id, "emergency", "Emergency", "", "🚨", emptyList())).single().jsonObject
        assertEquals(id.toString(), sent["i"]?.jsonPrimitive?.content)
        assertNull(circles(AppCircleDeclaration(slug = "other", name = "", description = "", emoji = "", drives = emptyList())).single().jsonObject["i"])
    }

    @Test
    fun blockListingIsAskedForAlsoOnADriveOnlyGranted() {
        val drive = TargetDriveAccessRequest("a", "t", "n", "d", listOf(DrivePermission.Read), blockEnumeration = true)
        assertEquals("true", drive.toJsonObject()["be"]?.jsonPrimitive?.content)
        assertEquals("true", drive.copy(grantOnly = true).toJsonObject()["be"]?.jsonPrimitive?.content)
        assertNull(drive.copy(blockEnumeration = null).toJsonObject()["be"])
    }
}
