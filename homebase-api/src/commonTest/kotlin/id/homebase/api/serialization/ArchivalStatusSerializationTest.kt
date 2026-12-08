package id.homebase.api.serialization

import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.ArchivalStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class ArchivalStatusSerializationTest {

    @Test
    fun aNumberThisAppDoesNotNameIsKeptBothWays() {
        val read = OdinSystemSerializer.deserialize<AppFileMetaData>("""{"fileType":7200,"archivalStatus":10}""")
        assertEquals(ArchivalStatus(10), read.archivalStatus)
        assertEquals(""""archivalStatus":10""", Regex(""""archivalStatus":\d+""").find(OdinSystemSerializer.serialize(read))?.value)
    }

    @Test
    fun theNamedNumbersAreTheServersOwn() {
        assertEquals(listOf(0, 1, 2), listOf(ArchivalStatus.None, ArchivalStatus.Archived, ArchivalStatus.Removed).map { it.value })
    }
}
