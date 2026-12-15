package id.homebase.api.client.auth

import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.HomebaseApp
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class OwnElseChatCredentialsTest {
    private val frodo = OdinId("frodo.dotyou.cloud")

    @Test
    fun chatsUntilTheAppIsSignedInHere() = runTest {
        val contacts = AppSession(HomebaseApp("contacts", Uuid.random()))
        val chat = CredentialsManager().apply { setActiveCredentials(ApiCredentials.create(frodo, "chat", SecureByteArray(ByteArray(16) { 1 }))) }
        val credentials = OwnElseChatCredentials(contacts, chat)

        assertEquals("chat", credentials.requireActiveCredentials().clientAccessToken)

        contacts.show(AppSignIns(frodo, mapOf("contacts" to AppSignIn("contacts", Base64.encode(ByteArray(16) { 6 }), Base64.encode(ByteArray(32) { 7 })))))
        assertEquals("contacts", credentials.requireActiveCredentials().clientAccessToken)

        contacts.forget()
        chat.removeActiveCredentials()
        assertNull(credentials.getActiveCredentials())
    }
}
