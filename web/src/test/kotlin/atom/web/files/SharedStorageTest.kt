package atom.web.files

import atom.ui.permission.SharedStorage
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedStorageTest {
    @Test
    fun shellCommandsThatReachSharedStorageAreSeen() {
        assertTrue(SharedStorage.mentions("ls -la /sdcard/Download"))
        assertTrue(SharedStorage.mentions("ls /sdcard"))
        assertTrue(SharedStorage.mentions("find /storage/emulated/0 -name '*.pdf'"))
        assertTrue(SharedStorage.mentions("mv '/sdcard/Download/a.pdf' /sdcard/Documents/"))
        assertTrue(SharedStorage.mentions("cd /storage/self/primary && ls"))
        assertTrue(SharedStorage.mentions("DIR=/sdcard/Documents; ls \$DIR"))
    }

    @Test
    fun otherPathsAreNot() {
        assertFalse(SharedStorage.mentions("ls /data/local/tmp"))
        assertFalse(SharedStorage.mentions("cat /workspace/notes.txt"))
        assertFalse(SharedStorage.mentions("ls ./sdcard-backup"))
        assertFalse(SharedStorage.mentions("ls /mnt/sdcardx"))
    }
}
