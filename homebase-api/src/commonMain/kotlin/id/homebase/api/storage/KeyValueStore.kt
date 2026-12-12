package id.homebase.api.storage

/** Where keys and sign-ins are kept between runs; tests keep them in memory. */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)

    /** Tells a value it can't read right now (a locked keychain) from one that isn't there. */
    fun read(key: String): SecureRead = get(key).toSecureRead()
}

object SecureKeyValueStore : KeyValueStore {
    override fun get(key: String) = SecureStorage.get(key)
    override fun put(key: String, value: String) = SecureStorage.put(key, value)
    override fun remove(key: String) = SecureStorage.remove(key)
    override fun read(key: String) = SecureStorage.read(key)
}
