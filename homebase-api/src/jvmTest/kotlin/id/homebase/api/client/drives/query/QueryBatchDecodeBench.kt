package id.homebase.api.client.drives.query

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import java.lang.management.ManagementFactory
import java.util.concurrent.Executors
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.measureTime
import kotlin.uuid.Uuid

/**
 * One server history page in chat (ChatServerHistory.fetchOlderPage): 335 encrypted message headers, as the
 * iPhone fetched on 2026-12-02. Times each stage, and the CPU the calling ("main") thread spends on the page
 * when queryBatch runs on it versus inside withContext(Dispatchers.Default). `QUERY_BATCH_BENCH=1`; see OPTIMIZE.md.
 */
class QueryBatchDecodeBench {

    private val secret = ByteArray(16) { it.toByte() }
    private val driveId = Uuid.random()
    private val conversationId = Uuid.random()

    @Test
    fun olderPageStages() = runBlocking {
        assumeTrue("Set QUERY_BATCH_BENCH=1 to run", System.getenv("QUERY_BATCH_BENCH") == "1")
        val count = System.getenv("QUERY_BATCH_BENCH_FILES")?.toInt() ?: 335
        val runs = System.getenv("QUERY_BATCH_BENCH_RUNS")?.toInt() ?: 15

        val plainBody = responseBody(count)
        val envelope = OdinSystemSerializer.serialize(CryptoHelper.encryptData(plainBody, secret))
        val creds = CredentialsManager().apply {
            setActiveCredentials(ApiCredentials.create(OdinId("owner.test"), "token", SecureByteArray(secret.copyOf())))
        }
        val provider = DriveQueryProvider(
            HttpClient(MockEngine { respond(envelope, HttpStatusCode.OK, headersOf("X-SSE", "1")) }),
            creds,
        )
        val request = QueryBatchRequest(FileQueryParams(groupId = listOf(conversationId)), QueryBatchResultOptionsRequest())

        val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val main = mainExecutor.asCoroutineDispatcher()
        val threads = ManagementFactory.getThreadMXBean()
        suspend fun mainCpu(block: suspend () -> Unit): Duration = withContext(main) {
            val before = threads.currentThreadCpuTime
            block()
            (threads.currentThreadCpuTime - before).nanoseconds
        }

        val envelopeDecrypt = mutableListOf<Duration>()
        val headerDecode = mutableListOf<Duration>()
        val dbUpsert = mutableListOf<Duration>()
        val mainCpuOnMain = mutableListOf<Duration>()
        val mainCpuOffMain = mutableListOf<Duration>()
        repeat(5 + runs) { i ->
            lateinit var plain: String
            val d1 = measureTime { plain = CryptoHelper.decryptContentAsString(envelope, secret) }
            lateinit var files: List<HomebaseFile>
            val d2 = measureTime { files = provider.mapQueryBatchResponse(plain, SecureByteArray(secret.copyOf())).searchResults }
            val dbm = DatabaseManager({ createInMemoryDatabase() })
            val d3 = measureTime {
                MainIndexMetaHelpers.HomebaseFileProcessor(dbm).baseUpsertEntryZapZap(Uuid.random(), driveId, files, null)
            }
            dbm.close()
            val onMain = mainCpu { provider.queryBatch(driveId, request) }
            val offMain = mainCpu { withContext(Dispatchers.Default) { provider.queryBatch(driveId, request) } }
            check(files.size == count)
            if (i >= 5) {
                envelopeDecrypt += d1; headerDecode += d2; dbUpsert += d3
                mainCpuOnMain += onMain; mainCpuOffMain += offMain
            }
        }
        main.close()

        fun List<Duration>.median() = sorted()[size / 2]
        println(
            "QueryBatchDecodeBench files=$count body=${plainBody.length / 1024} KB envelope=${envelope.length / 1024} KB runs=$runs (medians)\n" +
                "  envelope decrypt (OdinApiProviderBase.request)  ${envelopeDecrypt.median()}\n" +
                "  header decode (mapQueryBatchResponse)           ${headerDecode.median()}\n" +
                "  DB upsert (write lane, already off Main)        ${dbUpsert.median()}\n" +
                "  calling thread CPU, queryBatch on it (before)   ${mainCpuOnMain.median()}\n" +
                "  calling thread CPU, withContext(Default) (after) ${mainCpuOffMain.median()}"
        )
    }

    private suspend fun responseBody(count: Int): String {
        val start = 1_700_000_000_000L
        val files = (0 until count).map { i ->
            val key = KeyHeader.newRandom16()
            val content = """{"message":"${"Lorem ipsum dolor sit amet, consectetur adipiscing elit. ".repeat(3)}$i","deliveryStatus":20,"isEdited":false,"version":1}"""
            val file = ServerFile(
                fileId = Uuid.random(),
                driveId = driveId,
                fileState = FileState.Active,
                fileSystemType = FileSystemType.Standard,
                sharedSecretEncryptedKeyHeader = EncryptedKeyHeader.encryptKeyHeaderAes(
                    key, ByteArrayUtil.getRndByteArray(16), SecureByteArray(secret.copyOf()),
                ),
                fileMetadata = FileMetadata(
                    globalTransitId = Uuid.random(),
                    created = UnixTimeUtc(start - i),
                    updated = UnixTimeUtc(start - i),
                    isEncrypted = true,
                    senderOdinId = OdinId("samwise.gamgee.demo.rocks"),
                    originalAuthor = OdinId("samwise.gamgee.demo.rocks"),
                    appData = AppFileMetaData(
                        uniqueId = Uuid.random(),
                        fileType = 7878,
                        dataType = 0,
                        groupId = conversationId,
                        userDate = start - i,
                        content = Base64.encode(key.encryptDataAes(content.encodeToByteArray())),
                    ),
                    versionTag = Uuid.random(),
                ),
                serverMetadata = ServerMetadata(),
            )
            OdinSystemSerializer.serialize(file)
        }
        return """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":true,""" +
            """"cursorState":null,"searchResults":[${files.joinToString(",")}],"hasMoreRows":true}"""
    }
}
