package atom.app

import atom.app.integration.NavRequests
import atom.app.ui.Routes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

class ChatRequestQueueTest {
    @AfterTest
    fun clearNav() {
        NavRequests.pending.value?.let(NavRequests::consume)
    }

    @Test
    fun aRequestTakenAtOnceStillBringsTheChatForward() = runTest {
        val queue = ChatRequestQueue()
        // The chat's view model collects on Dispatchers.Main.immediate: posted from the main thread (a notification
        // tap, onNewIntent), the request is taken before any other observer runs. Unconfined does the same here.
        backgroundScope.launch(Dispatchers.Unconfined) { queue.pending.collect { it.forEach(queue::consume) } }
        // The screen's own observer (the old way to bring the chat forward) runs later, on the frame dispatcher.
        val seenByScreen = mutableListOf<List<ChatRequest>>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { queue.pending.collect { seenByScreen += it } }
        advanceUntilIdle()

        queue.post(ChatRequest.Open("c1"))
        advanceUntilIdle()

        assertTrue(queue.pending.value.isEmpty(), "the chat took the request")
        assertTrue(seenByScreen.all { it.isEmpty() }, "a later observer never sees it: $seenByScreen")
        assertEquals(NavRequests.Request.Open(Routes.CHAT), NavRequests.pending.value, "the chat screen is asked for anyway")
    }

    @Test
    fun everyRequestAsksForTheChat() {
        var shown = 0
        val queue = ChatRequestQueue(showChat = { shown++ })
        val open = ChatRequest.Open("c1")
        val share = ChatRequest.Share("hello", emptyList())
        queue.post(open)
        queue.post(share)
        assertEquals(2, shown)
        assertEquals(listOf(open, share), queue.pending.value)
        queue.consume(open)
        assertEquals(listOf<ChatRequest>(share), queue.pending.value)
    }
}
