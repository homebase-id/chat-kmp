package id.homebase.api.sync

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData

/** What a request said, from an app whose shared secret is 16 zero bytes. */
internal suspend inline fun <reified T> HttpRequestData.sent(): T =
    OdinSystemSerializer.deserialize(CryptoHelper.decryptContentAsString(body.toByteArray().decodeToString(), ByteArray(16)))

internal fun freshStart(vararg fileTypes: Int) = DriveSyncPolicy.FreshStart(
    first = FileQueryParams(fileType = fileTypes.toList()),
    startingPoint = { null },
    stopsAtStartingPoint = false,
    neverLeftOut = FileQueryParams(dataType = listOf(202)),
    neverLeftOutSince = UnixTimeUtc.ZeroTime,
    onNewestWritten = { _, _, _ -> },
)
