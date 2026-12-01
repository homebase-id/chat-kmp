package id.homebase.chat.widget

import id.homebase.resources.MR
import id.homebase.resources.upload_percent
import id.homebase.resources.upload_step_percent
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals

class UploadStepPercentTest {
    @Test
    fun theLoneTrailingPercentSignIsKept() {
        assertEquals("Compressing… 45%", runBlocking { getString(MR.string.upload_step_percent, "Compressing…", 45) })
        assertEquals("45%", runBlocking { getString(MR.string.upload_percent, 45) })
    }
}
