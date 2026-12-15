package id.homebase.api.client.auth

import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OwnElseChatCredentialsTest {
    private fun creds(token: String) = ApiCredentials.create(OdinId("frodo.dotyou.cloud"), token, SecureByteArray(ByteArray(16) { 1 }))

    @Test
    fun chatsUntilTheAppHasItsOwn() = runTest {
        val own = CredentialsManager()
        val chat = CredentialsManager().apply { setActiveCredentials(creds("chat")) }
        val credentials = OwnElseChatCredentials(own, chat)

        assertFalse(credentials.ownSignedIn())
        assertEquals("chat", credentials.requireActiveCredentials().clientAccessToken)

        own.setActiveCredentials(creds("contacts"))
        assertTrue(credentials.ownSignedIn())
        assertEquals("contacts", credentials.requireActiveCredentials().clientAccessToken)

        own.removeActiveCredentials()
        chat.removeActiveCredentials()
        assertNull(credentials.getActiveCredentials())
    }
}
