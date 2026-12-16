package id.homebase.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CallbackPortTest {
    @Test
    fun theSignInsPortIsFoundHoweverDeepItsUrlIsNested() {
        assertEquals(52870, callbackPort("https://frodo.dotyou.cloud/api/v2/youauth/authorize?redirect_uri=http%3A%2F%2Flocalhost%3A52870%2Fcb"))
        assertEquals(52870, callbackPort("https://frodo.dotyou.cloud/owner/appreg?return=https%3A%2F%2Ffrodo%3Fredirect_uri%3Dhttp%253A%252F%252Flocalhost%253A52870%252Fcb"))
        assertNull(callbackPort("https://frodo.dotyou.cloud/owner/appreg?return=https%3A%2F%2Fexample.com"))
        // A localhost elsewhere in the URL, unencoded, is the identity's, not the redirect's.
        assertEquals(52870, callbackPort("https://localhost:8443/api/v2/youauth/authorize?redirect_uri=http%3A%2F%2Flocalhost%3A52870%2Fcb"))
    }
}
