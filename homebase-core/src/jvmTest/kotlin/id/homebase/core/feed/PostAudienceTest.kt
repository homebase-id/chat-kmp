package id.homebase.core.feed

import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.PostAudience
import id.homebase.core.feed.services.isRestricted
import id.homebase.core.feed.services.toPostAudience
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostAudienceTest {

    @Test
    fun noAclIsPublic() {
        assertEquals(PostAudience.Public, (null as AccessControlList?).toPostAudience())
    }

    @Test
    fun securityGroupsMapToAudiences() {
        assertEquals(PostAudience.Public, acl("anonymous").toPostAudience())
        assertEquals(PostAudience.Authenticated, acl("authenticated").toPostAudience())
        assertEquals(PostAudience.AutoConnected, acl("autoconnected").toPostAudience())
        assertEquals(PostAudience.Connections, acl("connected").toPostAudience())
        assertEquals(PostAudience.Owner, acl("owner").toPostAudience())
    }

    @Test
    fun securityGroupMatchIsCaseInsensitive() {
        assertEquals(PostAudience.Public, acl("Anonymous").toPostAudience())
        assertEquals(PostAudience.Connections, acl("CONNECTED").toPostAudience())
    }

    @Test
    fun connectedWithCirclesIsCircles() {
        val restricted = AccessControlList(
            requiredSecurityGroup = "connected",
            circleIdList = listOf("11111111-1111-1111-1111-111111111111"),
        )
        assertEquals(PostAudience.Circles, restricted.toPostAudience())
    }

    @Test
    fun unknownOrMissingSecurityGroupIsOwnerNotPublic() {
        assertEquals(PostAudience.Owner, acl("something-new").toPostAudience())
        assertEquals(PostAudience.Owner, acl("").toPostAudience())
        assertEquals(PostAudience.Owner, AccessControlList().toPostAudience())
    }

    @Test
    fun onlyPublicAndAuthenticatedAreUnrestricted() {
        assertFalse(PostAudience.Public.isRestricted)
        assertFalse(PostAudience.Authenticated.isRestricted)
        assertTrue(PostAudience.AutoConnected.isRestricted)
        assertTrue(PostAudience.Connections.isRestricted)
        assertTrue(PostAudience.Circles.isRestricted)
        assertTrue(PostAudience.Owner.isRestricted)
    }

    private fun acl(group: String) = AccessControlList(requiredSecurityGroup = group)
}
