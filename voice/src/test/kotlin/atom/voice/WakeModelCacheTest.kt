package atom.voice

import atom.core.ondevice.WakeModels
import atom.core.ondevice.WakeModelsLoad
import atom.voice.engine.WakeModelCache
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WakeModelCacheTest {
    private class FakeModels : WakeModels {
        override val classifierFrames = 16
        var closed = 0
        override fun melspectrogram(audio: FloatArray, out: FloatArray) {}
        override fun embedding(melWindow: FloatArray, out: FloatArray) {}
        override fun classify(embeddings: FloatArray): Float = 0f
        override fun close() {
            closed++
        }
    }

    private class Loader(var fail: Boolean = false) {
        val made = mutableListOf<FakeModels>()
        fun load(): WakeModelsLoad =
            if (fail) WakeModelsLoad.Failed("no pack") else WakeModelsLoad.Ok(FakeModels().also { made += it })
    }

    private fun WakeModelCache.session(): WakeModels {
        val r = assertIs<WakeModelsLoad.Ok>(acquire())
        release()
        return r.models
    }

    @Test
    fun loadsOnceForManySessions() {
        val loader = Loader()
        var loadedCalls = 0
        val cache = WakeModelCache(loader::load) { loadedCalls++ }
        val first = cache.session()
        // Paused (screen off), resumed, a command, the microphone busy and back: every session reuses the models.
        repeat(5) { assertSame(first, cache.session()) }
        assertEquals(1, loader.made.size)
        assertEquals(1, cache.loads)
        assertEquals(1, loadedCalls)
        assertEquals(0, loader.made.single().closed, "kept between sessions")
        cache.close()
        assertEquals(1, loader.made.single().closed, "closed with the service")
    }

    @Test
    fun failedLoadIsTriedAgainNextSession() {
        val loader = Loader(fail = true)
        val cache = WakeModelCache(loader::load)
        assertIs<WakeModelsLoad.Failed>(cache.acquire())
        loader.fail = false // the pack was installed
        cache.session()
        cache.session()
        assertEquals(1, loader.made.size)
    }

    @Test
    fun loaderExceptionIsAFailedLoad() {
        val cache = WakeModelCache({ throw IllegalStateException("boom") })
        val r = assertIs<WakeModelsLoad.Failed>(cache.acquire())
        assertEquals("boom", r.reason)
    }

    @Test
    fun sessionThatFailedDiscardsTheModels() {
        val loader = Loader()
        val cache = WakeModelCache(loader::load)
        assertIs<WakeModelsLoad.Ok>(cache.acquire())
        cache.release(discard = true)
        assertEquals(1, loader.made[0].closed)
        cache.session()
        assertEquals(2, loader.made.size)
    }

    @Test
    fun closeWhileInUseClosesOnRelease() {
        val loader = Loader()
        val cache = WakeModelCache(loader::load)
        assertIs<WakeModelsLoad.Ok>(cache.acquire())
        cache.close()
        assertEquals(0, loader.made[0].closed, "a running session still uses them")
        cache.release()
        assertEquals(1, loader.made[0].closed)
        assertIs<WakeModelsLoad.Failed>(cache.acquire())
        assertEquals(1, loader.made.size, "nothing is loaded after close")
    }

    @Test
    fun secondSessionWaitsForTheFirstToRelease() {
        val loader = Loader()
        val cache = WakeModelCache(loader::load)
        val first = assertIs<WakeModelsLoad.Ok>(cache.acquire())
        val got = CountDownLatch(1)
        var second: WakeModelsLoad? = null
        val t = thread {
            second = cache.acquire()
            got.countDown()
        }
        assertFalse(got.await(200, TimeUnit.MILLISECONDS), "never two sessions on the same interpreters")
        cache.release()
        assertTrue(got.await(5, TimeUnit.SECONDS))
        t.join()
        assertSame(first.models, assertIs<WakeModelsLoad.Ok>(second).models)
        cache.release()
        assertEquals(1, loader.made.size)
    }

    @Test
    fun closeWakesAWaitingSession() {
        val cache = WakeModelCache(Loader()::load)
        assertIs<WakeModelsLoad.Ok>(cache.acquire())
        var second: WakeModelsLoad? = null
        val t = thread { second = cache.acquire() }
        Thread.sleep(100)
        cache.close()
        t.join(5_000)
        assertFalse(t.isAlive)
        assertIs<WakeModelsLoad.Failed>(second)
        cache.release()
    }
}
