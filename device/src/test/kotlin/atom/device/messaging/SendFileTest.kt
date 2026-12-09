package atom.device.messaging

import atom.core.io.deleteTreeNoFollow
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SendFileTest {
    @Test
    fun typesByExtension() {
        assertEquals("image/jpeg", SendFile.mime("IMG_2026.JPG"))
        assertEquals("video/mp4", SendFile.mime("VID_1.mp4"))
        assertEquals("application/pdf", SendFile.mime("bill.pdf"))
        assertEquals("application/octet-stream", SendFile.mime("notes"))
        assertEquals("the photo", SendFile.kind("image/png"))
        assertEquals("the file", SendFile.kind("application/pdf"))
    }

    @Test
    fun theWhatsAppChatId() {
        assertEquals("919812345678@s.whatsapp.net", SendFile.jid("+91 98123-45678"))
    }

    @Test
    fun filesThatCannotBeSent() {
        val dir = kotlin.io.path.createTempDirectory("sendfile").toFile()
        try {
            val photo = File(dir, "a.jpg").apply { writeBytes(ByteArray(10)) }
            assertNull(SendFile.problem(photo))
            assertTrue(SendFile.problem(File(dir, "missing.jpg"))!!.contains("files_search"))
            assertNotNull(SendFile.problem(dir))
            assertTrue(SendFile.problem(photo, bytes = SendFile.MAX_BYTES + 1)!!.contains("MB"))
        } finally {
            dir.deleteTreeNoFollow()
        }
    }
}
