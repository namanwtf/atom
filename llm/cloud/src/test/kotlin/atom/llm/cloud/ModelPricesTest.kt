package atom.llm.cloud

import atom.core.agent.SessionStats
import atom.core.llm.ModelPrice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelPricesTest {
    private val catalog = """
        {"openai":{"id":"openai","name":"OpenAI","npm":"@ai-sdk/openai","models":{
           "gpt-x":{"id":"gpt-x","cost":{"input":2,"output":8,"cache_read":0.5}}}},
         "router":{"id":"router","name":"Router","npm":"@ai-sdk/openai-compatible","api":"https://r.example/v1","models":{
           "gpt-x":{"id":"gpt-x","cost":{"input":3,"output":9}},
           "acme/fast":{"id":"acme/fast","cost":{"input":0.1,"output":0.4}},
           "free":{"id":"free","cost":{"input":0}}}}}
    """.trimIndent()

    @Test
    fun parsesPricesAndPrefersTheMaker() {
        val index = ModelsDev.priceIndex(ModelsDev.parse(catalog))
        assertEquals(ModelPrice(2.0, 8.0, 0.5), ModelsDev.priceFor(index, "gpt-x"))
        assertEquals(ModelPrice(2.0, 8.0, 0.5), ModelsDev.priceFor(index, "GPT-X"))
        assertEquals(ModelPrice(0.1, 0.4), ModelsDev.priceFor(index, "acme/fast"))
        assertEquals(ModelPrice(0.1, 0.4), ModelsDev.priceFor(index, "fast"))
        assertEquals(ModelPrice(2.0, 8.0, 0.5), ModelsDev.priceFor(index, "openai/gpt-x"))
        assertNull(ModelsDev.priceFor(index, "free"), "a price without an output rate is not a price")
        assertNull(ModelsDev.priceFor(index, "unknown"))
        assertNull(ModelsDev.priceFor(index, ""))
    }

    @Test
    fun costIsTokensTimesPricePerMillion() {
        val p = ModelPrice(2.0, 8.0, 0.5)
        // 10k input of which 4k cached, 1k output: 6000*2 + 4000*0.5 + 1000*8 = 22000 micro-dollars.
        assertEquals(22_000L, p.costMicros(10_000, 1_000, 4_000))
        assertEquals(28_000L, ModelPrice(2.0, 8.0).costMicros(10_000, 1_000, 4_000))
        assertEquals(0L, p.costMicros(-5, -5, -5))
        assertEquals(50L, p.costMicros(100, 0, 5_000), "cached tokens never exceed the input")
    }

    @Test
    fun statsAddUpOnlyPricedCalls() {
        val s = SessionStats(modelCalls = 3).withCost(1_500).withCost(null).withCost(500)
        assertEquals(2_000L, s.costMicros)
        assertEquals(1, s.unpricedCalls)
        assertEquals(2, s.pricedCalls)
        assertEquals(1, s.callsWithoutCost)
        assertTrue(s.costKnown)
        assertFalse(SessionStats(modelCalls = 1).withCost(null).costKnown)
        // A chat from before the cost meter: requests counted, none priced. No cost is shown, not a false $0.
        assertFalse(SessionStats(modelCalls = 4).costKnown)
        val old = SessionStats(modelCalls = 5).withCost(300)
        assertTrue(old.costKnown)
        assertEquals(4, old.callsWithoutCost)
    }
}
