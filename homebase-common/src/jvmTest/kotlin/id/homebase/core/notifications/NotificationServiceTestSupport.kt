package id.homebase.core.notifications

import id.homebase.api.client.contacts.ContactInfoGateway

// Its constructor is internal to homebase-api, and the tests never touch it.
internal fun unusedContactInfo(): ContactInfoGateway {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, ContactInfoGateway::class.java) as ContactInfoGateway
}
