package id.homebase.api.interop

import platform.Foundation.NSMutableArray
import platform.darwin.NSObject
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ObjCReferenceEqualityTest {
    @Test
    fun sameObjCObjectReadTwiceIsEqualButNotIdentical() {
        val array = NSMutableArray()
        array.addObject(NSObject())

        val first = array.objectAtIndex(0u)
        val second = array.objectAtIndex(0u)

        assertTrue(first == second)
        assertFalse(first === second)
    }
}
