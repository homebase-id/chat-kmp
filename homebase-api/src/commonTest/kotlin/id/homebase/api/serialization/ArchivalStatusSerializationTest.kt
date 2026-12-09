package id.homebase.api.serialization

import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.ArchivalStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArchivalStatusSerializationTest {

    @Test
    fun aNumberThisAppDoesNotNameIsKeptBothWays() {
        val read = OdinSystemSerializer.deserialize<AppFileMetaData>("""{"fileType":7200,"archivalStatus":10}""")
        assertEquals(ArchivalStatus(10), read.archivalStatus)
        assertTrue(""""archivalStatus":10""" in OdinSystemSerializer.serialize(read))
    }
}
