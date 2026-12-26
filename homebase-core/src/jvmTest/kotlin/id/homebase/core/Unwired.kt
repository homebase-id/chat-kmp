package id.homebase.core

import sun.misc.Unsafe

/** A [T] only held, never called: built without its constructor. */
internal inline fun <reified T : Any> unwired(): T =
    (Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe).allocateInstance(T::class.java) as T
