package atom.general.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The release read from github.com's pages when the API's hourly limit is used up. */
class WebReleaseTest {
    private val slug = "namanwtf/atom"
    private val dl = "https://github.com/$slug/releases/download/v4.0.9/"

    @Test
    fun theLatestTagComesOnlyFromThisRepositorysRedirect() {
        assertEquals("v4.0.9", ReleaseFiles.tagFromLocation(slug, "https://github.com/$slug/releases/tag/v4.0.9"))
        assertNull(ReleaseFiles.tagFromLocation(slug, "https://github.com/$slug/releases"), "no releases yet")
        assertNull(ReleaseFiles.tagFromLocation(slug, "https://github.com/other/atom/releases/tag/v9.9.9"))
        assertNull(ReleaseFiles.tagFromLocation(slug, "https://github.com/$slug/releases/tag/v1/../../x"))
        assertNull(ReleaseFiles.tagFromLocation(slug, null))
    }

    @Test
    fun theAppAndPackAreFoundWithTheirSizes() {
        val sizes = mapOf(dl + "atom-4.0.9.apk" to 90_000_000L, dl + "atom-ondevice-4.0.9.apk" to 400_000_000L)
        val release = assertNotNull(ReleaseFiles.buildWebRelease(slug, "v4.0.9") { sizes[it] })
        assertEquals("https://github.com/$slug/releases/tag/v4.0.9", release.htmlUrl)

        val update = Releases.evaluate(slug, "4.0.8", release)
        val apk = assertNotNull((update as UpdateStatus.Available).apk)
        assertEquals(dl + "atom-4.0.9.apk", apk.url)
        assertEquals(90_000_000L, apk.size)
        assertEquals(dl + "atom-4.0.9.apk.sha256", apk.sha256Url)

        val pack = assertNotNull(ReleaseFiles.asset(slug, release, Releases.packAssetName("4.0.9")))
        assertEquals(400_000_000L, pack.size)
        assertEquals(UpdateStatus.UpToDate("4.0.9"), Releases.evaluate(slug, "4.0.9", release))
    }

    @Test
    fun thePackTagHoldsOnlyThePack() {
        // Going forward the pack is on its own prerelease, so the web fallback resolves it by the "pack-v<version>"
        // tag; the app apk is not published there.
        val packDl = "https://github.com/$slug/releases/download/pack-v4.0.9/"
        val sizes = mapOf(packDl + "atom-ondevice-4.0.9.apk" to 400_000_000L)
        val release = assertNotNull(ReleaseFiles.buildWebRelease(slug, "pack-v4.0.9") { sizes[it] })
        assertEquals("https://github.com/$slug/releases/tag/pack-v4.0.9", release.htmlUrl)

        val pack = assertNotNull(ReleaseFiles.asset(slug, release, Releases.packAssetName("4.0.9")))
        assertEquals(400_000_000L, pack.size)
        assertEquals(packDl + "atom-ondevice-4.0.9.apk.sha256", pack.sha256Url)
        // The pack tag never offers an app update, even when the app apk is absent.
        assertNull(Releases.pickApk(slug, release))
    }

    @Test
    fun theSizeComesFromTheContentRangeTotal() {
        // The download host refuses HEAD, so the size is read from a one-byte range request.
        assertEquals(123L, ReleaseFiles.totalFromContentRange("bytes 0-0/123"))
        assertEquals(400_000_000L, ReleaseFiles.totalFromContentRange(" bytes 0-0/400000000 "))
        assertNull(ReleaseFiles.totalFromContentRange("bytes 0-0/*"), "unknown total")
        assertNull(ReleaseFiles.totalFromContentRange("bytes */123"), "unsatisfied range")
        assertNull(ReleaseFiles.totalFromContentRange("bytes 0-0/"))
        assertNull(ReleaseFiles.totalFromContentRange("bytes 0-0/12x"))
        assertNull(ReleaseFiles.totalFromContentRange("bytes 0-0/0"))
        assertNull(ReleaseFiles.totalFromContentRange(""))
        assertNull(ReleaseFiles.totalFromContentRange(null))
    }

    @Test
    fun nothingFoundIsNoRelease() {
        assertNull(ReleaseFiles.buildWebRelease(slug, "v4.0.9") { null })
        assertNull(ReleaseFiles.buildWebRelease(slug, "v4.0.9") { 0L })
        assertNull(ReleaseFiles.buildWebRelease(slug, "not-a-version") { 1L })
    }
}
