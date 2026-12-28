package id.homebase.api.client.contacts

import id.homebase.api.client.drives.files.RecipientSeals
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.peer.DrivePublicKey
import id.homebase.api.client.peer.PeerDriveKeys
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.Md5
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.crypto.jwkOf
import id.homebase.api.crypto.newP384Point as point
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createRawInMemoryDriver
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

class ContactKeysTest {

    private val sam = OdinId("sam.dotyou.cloud")
    private val merry = OdinId("merry.dotyou.cloud")
    private val pippin = OdinId("pippin.dotyou.cloud")

    private var now = 0L
    private var me = Uuid.random()

    private val offline = IllegalStateException("offline")

    private class Friend(var answer: ContactKeysAnswer?, var fails: Boolean = false, val failure: Exception? = null)

    private data class Setup(val keys: ContactKeys, val asked: MutableList<OdinId>, val askedDrive: MutableList<OdinId>)

    private fun setup(friends: Map<OdinId, Friend>, driveAnswer: (OdinId) -> DrivePublicKey = { throw NotFoundException() }): Setup {
        val asked = mutableListOf<OdinId>()
        val askedDrive = mutableListOf<OdinId>()
        val keys = ContactKeys(
            store = DatabaseManager({ createRawInMemoryDriver() }).contactKeys,
            identityId = { me },
            keysOf = { odinId ->
                asked += odinId
                val friend = friends[odinId] ?: return@ContactKeys null
                if (friend.fails) throw friend.failure ?: offline
                friend.answer
            },
            peer = PeerDriveKeys { odinId, _, _ -> askedDrive += odinId; driveAnswer(odinId) },
            now = { now },
        )
        return Setup(keys, asked, askedDrive)
    }

    private fun driveKey(point: ByteArray, drive: PeerDrive = PeerDrive.Chat, keyId: String = ZkSeal.driveKeyId(point), alg: String = "P-384") =
        WireKey(
            kind = "driveWriteOnly", alg = alg, key = Base64.encode(point), keyId = keyId,
            appSlug = drive.appSlug, driveSlug = drive.driveSlug, isZeroKnowledge = true, sharingModel = JsonPrimitive("private"), callerMayWrite = true,
        )

    private fun keysFile(owner: OdinId, versionTag: Uuid, state: FileState = FileState.Active, fileType: Int = ContactKeys.KEYS_FILE_TYPE) = HomebaseFile(
        fileId = Uuid.random(),
        driveId = SystemDriveConstants.contactDrive.alias,
        fileState = state,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        fileMetadata = FileMetadata(
            versionTag = versionTag,
            // As odin-core soft-deletes: the content emptied, the group id (the contact's id) kept.
            appData = AppFileMetaData(
                uniqueId = Uuid.random(), fileType = fileType, groupId = Md5.toGuidId(owner.domainName),
                content = if (state == FileState.Deleted) "" else """{"format":1,"odinId":"${owner.domainName}"}""",
            ),
        ),
        serverMetadata = ServerMetadata(),
    )

    @Test
    fun aFriendsKeysAreAskedForOnceAndThenSealedToWithNoNetwork() = runBlocking {
        val samPoint = point()
        val samFriend = Friend(ContactKeysAnswer(1, listOf(driveKey(samPoint))))
        val (keys, asked) = setup(mapOf(sam to samFriend))

        assertContentEquals(samPoint, assertIs<PeerKey.Ready>(keys.driveKey(sam, PeerDrive.Chat)).key.bytes)
        samFriend.fails = true
        val again = assertIs<PeerKey.Ready>(keys.driveKey(sam, PeerDrive.Chat))

        assertContentEquals(samPoint, again.key.bytes)
        assertEquals(true, again.isZeroKnowledge)
        assertEquals("private", again.sharingModel)
        assertEquals(listOf(sam), asked, "the second lookup reads the device's copy")
    }

    @Test
    fun withoutTheirKeysFileTheDriveIsAskedForAndOfflineNothingIsKnown() = runBlocking {
        val samPoint = point()
        val filesyncPoint = point()
        val friends = mapOf(
            sam to Friend(ContactKeysAnswer(1, listOf(driveKey(filesyncPoint, PeerDrive("filesync", "files"))))),
            pippin to Friend(null, fails = true),
        )
        val jwk = jwkOf(samPoint)
        val setup = setup(friends) { odinId ->
            when (odinId) {
                sam -> DrivePublicKey(jwk, isZeroKnowledge = true)
                pippin -> throw IllegalStateException("offline")
                else -> throw NotFoundException()
            }
        }

        val found = setup.keys.driveKeys(listOf(sam, merry, pippin, sam), PeerDrive.Chat)

        assertContentEquals(samPoint, assertIs<PeerKey.Ready>(found.getValue(sam)).key.bytes, "a drive their keys don't list")
        assertEquals(PeerKey.NoDrive, found.getValue(merry), "not connected")
        assertIs<PeerKey.Unknown>(found.getValue(pippin), "our server failed and so did theirs: nothing held")
        assertEquals(3, setup.asked.size, "each is asked for once")
        assertEquals(setOf(sam, pippin), setup.askedDrive.toSet(), "the keys route failing falls back to their drive")
        assertContentEquals(filesyncPoint, assertIs<PeerKey.Ready>(setup.keys.driveKey(sam, PeerDrive("filesync", "files"))).key.bytes)
    }

    @Test
    fun someoneWithNoKeyToGiveIsAskedAgainOnlyAfterAWhile_whenTheCallerSaysSo() = runBlocking {
        val setup = setup(mapOf(pippin to Friend(null, fails = true)))
        suspend fun lookup() = setup.keys.driveKeys(listOf(pippin), PeerDrive.Chat, askAgainAfter = 5.minutes).getValue(pippin)

        assertEquals(PeerKey.NoDrive, lookupAt(0) { lookup() })
        assertEquals(PeerKey.NoDrive, lookupAt(299_999) { lookup() })
        assertEquals(1, setup.asked.size, "asked a moment ago")
        setup.keys.driveKey(pippin, PeerDrive.Chat)
        assertEquals(2, setup.asked.size, "a caller that doesn't say so asks")
        lookupAt(599_999) { lookup() }
        assertEquals(3, setup.asked.size, "five minutes later they are asked again")
        lookupAt(1) { lookup() }
        assertEquals(4, setup.asked.size, "a clock set back doesn't stretch the wait")
        me = Uuid.random()
        lookup()
        assertEquals(5, setup.asked.size, "another identity asks for itself")
    }

    @Test
    fun aKeyThatArrivesMeanwhileIsUsedAtOnce() = runBlocking {
        val pippinPoint = point()
        val friend = Friend(null, fails = true)
        val setup = setup(mapOf(pippin to friend))
        setup.keys.driveKeys(listOf(pippin), PeerDrive.Chat, askAgainAfter = 5.minutes)

        friend.fails = false
        friend.answer = ContactKeysAnswer(1, listOf(driveKey(pippinPoint)))
        setup.keys.synced(listOf(keysFile(pippin, Uuid.random())))

        val found = setup.keys.driveKeys(listOf(pippin), PeerDrive.Chat, askAgainAfter = 5.minutes).getValue(pippin)
        assertContentEquals(pippinPoint, assertIs<PeerKey.Ready>(found).key.bytes)
    }

    @Test
    fun onlyTheirServersFailureIsRemembered_notOurOwn() = runBlocking {
        val ours = listOf(NetworkException(IllegalStateException("no network")), IllegalStateException("our server answered 503"))
        for (failure in ours + ClientException(400, message = "Failed while calling remote identity", correlationId = null, problem = ProblemDetails())) {
            val setup = setup(mapOf(pippin to Friend(null, fails = true, failure = failure))) { throw failure }

            repeat(2) { setup.keys.driveKeys(listOf(pippin), PeerDrive.Chat, askAgainAfter = 5.minutes) }

            assertEquals(if (failure in ours) 2 else 1, setup.askedDrive.size, "$failure")
        }
    }

    @Test
    fun aKeyTheirKeysFileDoesNotListIsRememberedToo_untilItIsForgotten() = runBlocking {
        val jwk = jwkOf(point())
        val setup = setup(mapOf(sam to Friend(ContactKeysAnswer(1, emptyList())))) { DrivePublicKey(jwk, isZeroKnowledge = true) }
        suspend fun lookup() = setup.keys.driveKeys(listOf(sam), PeerDrive.Chat, askAgainAfter = 5.minutes).getValue(sam)

        repeat(2) { assertIs<PeerKey.Ready>(lookup()) }
        assertEquals(1, setup.askedDrive.size)
        setup.keys.forget(sam)
        lookup()
        assertEquals(2, setup.askedDrive.size, "a refused key is asked for again at once")
    }

    @Test
    fun aChatSendAsksAtMostOnceInAWhile_untilTheKeyIsDropped() = runBlocking {
        val setup = setup(emptyMap())
        val seals = RecipientSeals(setup.keys)

        repeat(2) { assertEquals(emptyMap(), seals.seal(SystemDriveConstants.chatDrive.alias, listOf(sam), KeyHeader.newRandom16())) }

        assertEquals(1, setup.asked.size)
        seals.dropKeys(listOf(sam))
        seals.seal(SystemDriveConstants.chatDrive.alias, listOf(sam), KeyHeader.newRandom16())
        assertEquals(2, setup.asked.size)
    }

    private suspend fun <T> lookupAt(at: Long, lookup: suspend () -> T): T {
        now = at
        return lookup()
    }

    @Test
    fun onlyACurrentWellFormedKeyIsKept_andAnAlgorithmThisAppDoesNotKnowIsUnsupported() = runBlocking {
        val good = point()
        val friends = mapOf(
            sam to Friend(ContactKeysAnswer(1, listOf(driveKey(good).copy(retired = JsonPrimitive(1L)), driveKey(good, keyId = "zkseal1:1")))),
            merry to Friend(ContactKeysAnswer(1, listOf(driveKey(good, alg = "ML-KEM-768")))),
            pippin to Friend(ContactKeysAnswer(1, listOf(driveKey(good, alg = "ML-KEM-768"), driveKey(good)))),
        )
        val setup = setup(friends)

        val found = setup.keys.driveKeys(listOf(sam, merry, pippin), PeerDrive.Chat)

        assertEquals(PeerKey.NoDrive, found.getValue(sam), "a retired key and one whose id isn't its own are dropped; the drive is then asked for")
        assertEquals(PeerKey.Unsupported, found.getValue(merry))
        assertEquals("P-384", assertIs<PeerKey.Ready>(found.getValue(pippin)).key.alg)
    }

    @Test
    fun aCirclesKeyIsSealedOnlyToAPrivateDrive_andEveryoneElseWaitsWithWhy() = runBlocking {
        val samPoint = point()
        val gandalf = OdinId("gandalf.dotyou.cloud")
        val friends = mapOf(
            sam to Friend(ContactKeysAnswer(1, listOf(driveKey(samPoint)))),
            merry to Friend(ContactKeysAnswer(1, listOf(driveKey(point()).copy(isZeroKnowledge = false)))),
            pippin to Friend(null, fails = true),
        )
        val setup = setup(friends) { throw offline }

        val targets = setup.keys.privateDriveKeys(listOf(sam, merry, pippin, gandalf), PeerDrive.Chat)

        assertEquals(setOf(sam), targets.points.keys)
        assertContentEquals(samPoint, targets.points.getValue(sam))
        assertEquals(mapOf(merry to SealWait.NotPrivate, pippin to SealWait.Unreachable, gandalf to SealWait.NoDrive), targets.waiting)
    }

    @Test
    fun aKeysFileThatSyncsIsTakenInOncePerVersion_andForgetAsksAgain() = runBlocking {
        val first = point()
        val second = point()
        val samFriend = Friend(ContactKeysAnswer(1, listOf(driveKey(first))))
        val setup = setup(mapOf(sam to samFriend))
        val v1 = Uuid.random()

        setup.keys.synced(listOf(keysFile(sam, v1), keysFile(merry, v1, fileType = ContactsProvider.CONTACT_FILE_TYPE)))
        setup.keys.synced(listOf(keysFile(sam, v1)))
        assertEquals(listOf(sam), setup.asked, "the same version again isn't asked for; a contact file isn't a keys file")

        samFriend.fails = true
        assertContentEquals(first, assertIs<PeerKey.Ready>(setup.keys.driveKey(sam, PeerDrive.Chat)).key.bytes)

        val samWithNewKey = Friend(ContactKeysAnswer(1, listOf(driveKey(second))))
        val renewed = setup(mapOf(sam to samWithNewKey))
        renewed.keys.synced(listOf(keysFile(sam, v1)))
        renewed.keys.synced(listOf(keysFile(sam, Uuid.random())))
        assertEquals(listOf(sam, sam), renewed.asked, "a new version is asked for again")

        renewed.keys.forget(sam)
        renewed.keys.driveKey(sam, PeerDrive.Chat)
        assertEquals(3, renewed.asked.size, "a forgotten friend's keys file is read again")
        assertEquals(emptyList(), renewed.askedDrive)

        renewed.keys.synced(listOf(keysFile(sam, Uuid.random())))
        assertEquals(4, renewed.asked.size, "a new keys file is taken in")
        renewed.keys.synced(listOf(keysFile(sam, Uuid.random(), FileState.Deleted)))
        renewed.keys.driveKey(sam, PeerDrive.Chat)
        assertEquals(5, renewed.asked.size, "a deleted keys file drops what was held")
    }

    @Test
    fun aFirstReadKeepsTheKeysFilesVersion_soTheFileSyncingNextIsNotReadAgain() = runBlocking {
        val v1 = Uuid.random()
        val samFriend = Friend(ContactKeysAnswer(1, listOf(driveKey(point())), versionTag = v1))
        val setup = setup(mapOf(sam to samFriend))

        setup.keys.driveKey(sam, PeerDrive.Chat)
        setup.keys.synced(listOf(keysFile(sam, v1)))
        assertEquals(listOf(sam), setup.asked, "the route's version is the file's")

        setup.keys.synced(listOf(keysFile(sam, Uuid.random())))
        assertEquals(listOf(sam, sam), setup.asked, "a newer file is read")
    }

    @Test
    fun aKeysFileInAFormatThisAppDoesNotKnowIsNotKept() = runBlocking {
        val samPoint = point()
        val samFriend = Friend(ContactKeysAnswer(2, listOf(driveKey(point()))))
        val setup = setup(mapOf(sam to samFriend)) { DrivePublicKey(jwkOf(samPoint), isZeroKnowledge = true) }

        repeat(2) { assertContentEquals(samPoint, assertIs<PeerKey.Ready>(setup.keys.driveKey(sam, PeerDrive.Chat)).key.bytes) }

        assertEquals(listOf(sam, sam), setup.asked, "nothing stored: their keys file is read each time")
        assertEquals(listOf(sam, sam), setup.askedDrive, "their drive is asked instead")
        setup.keys.synced(listOf(keysFile(sam, Uuid.random())))
        setup.keys.driveKey(sam, PeerDrive.Chat)
        assertEquals(4, setup.asked.size, "nor kept when it syncs")
    }

    @Test
    fun aChangedKeysFileThatCanNotBeReadDropsTheOldKeys_andTheNextLookupReadsItAgain() = runBlocking {
        val first = point()
        val second = point()
        val samFriend = Friend(ContactKeysAnswer(1, listOf(driveKey(first))))
        val setup = setup(mapOf(sam to samFriend))
        setup.keys.synced(listOf(keysFile(sam, Uuid.random())))

        samFriend.fails = true
        setup.keys.synced(listOf(keysFile(sam, Uuid.random())))
        samFriend.fails = false
        samFriend.answer = ContactKeysAnswer(1, listOf(driveKey(second)))

        assertContentEquals(second, assertIs<PeerKey.Ready>(setup.keys.driveKey(sam, PeerDrive.Chat)).key.bytes)
        assertEquals(listOf(sam, sam, sam), setup.asked)
    }
}
