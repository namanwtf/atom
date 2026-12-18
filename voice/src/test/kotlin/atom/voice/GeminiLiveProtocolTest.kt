package atom.voice

import atom.core.llm.ToolSpec
import atom.voice.live.GeminiLive
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class GeminiLiveProtocolTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun picksANativeAudioLiveModelOverOthers() {
        val models = obj(
            """{"models":[
              {"name":"models/gemini-9.0-pro","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-3.0-flash-live","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-3.5-flash-native-audio-preview","supportedGenerationMethods":["bidiGenerateContent","countTokens"]},
              {"name":"models/gemini-3.5-flash-lite-native-audio","supportedGenerationMethods":["bidiGenerateContent"]}
            ]}""",
        )
        assertEquals("models/gemini-3.5-flash-native-audio-preview", GeminiLive.pickModel(models))
    }

    @Test
    fun newerVersionWinsAndTenSortsAboveNine() {
        val models = obj(
            """{"models":[
              {"name":"models/gemini-9.5-flash-live","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-10.0-flash-live","supportedGenerationMethods":["bidiGenerateContent"]}
            ]}""",
        )
        assertEquals("models/gemini-10.0-flash-live", GeminiLive.pickModel(models))
    }

    @Test
    fun noLiveModelGivesNull() {
        assertNull(GeminiLive.pickModel(obj("""{"models":[{"name":"models/x","supportedGenerationMethods":["generateContent"]}]}""")))
        assertNull(GeminiLive.pickModel(obj("{}")))
    }

    @Test
    fun setupCarriesModelVoiceToolsAndCompression() {
        val tool = ToolSpec(
            "tap", "Tap an element",
            obj("""{"type":"object","additionalProperties":false,"properties":{"id":{"type":"string","description":"Element id","default":"n1"},"mode":{"type":["string","null"],"enum":["a","b"]}},"required":["id"]}"""),
        )
        val setup = GeminiLive.setup("gemini-live", "Be brief.", listOf(tool))["setup"]!!.jsonObject
        assertEquals("models/gemini-live", setup["model"]!!.jsonPrimitive.content)
        assertEquals("AUDIO", setup["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        assertTrue("contextWindowCompression" in setup)
        assertTrue("inputAudioTranscription" in setup)
        val params = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject["parameters"]!!.jsonObject
        assertEquals("OBJECT", params["type"]!!.jsonPrimitive.content)
        assertFalse("additionalProperties" in params)
        val id = params["properties"]!!.jsonObject["id"]!!.jsonObject
        assertEquals("STRING", id["type"]!!.jsonPrimitive.content)
        assertFalse("default" in id)
        val mode = params["properties"]!!.jsonObject["mode"]!!.jsonObject
        assertEquals("STRING", mode["type"]!!.jsonPrimitive.content)
        assertEquals("true", mode["nullable"]!!.jsonPrimitive.content)
        assertEquals(2, mode["enum"]!!.jsonArray.size)
        // A model name that already has its prefix is not prefixed twice.
        assertEquals("models/m", GeminiLive.setup("models/m", "", emptyList())["setup"]!!.jsonObject["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun audioAndFramesAreBase64WithTheirTypes() {
        val audio = GeminiLive.audio(byteArrayOf(1, 2, 3))["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        assertContentEquals(byteArrayOf(1, 2, 3), Base64.getDecoder().decode(audio["data"]!!.jsonPrimitive.content))
        val video = GeminiLive.frame(byteArrayOf(9))["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("image/jpeg", video["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun toolResponseNamesTheCall() {
        val r = GeminiLive.toolResponse("c1", "tap", "Tapped.", isError = false)["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("c1", r["id"]!!.jsonPrimitive.content)
        assertEquals("Tapped.", r["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
        val e = GeminiLive.toolResponse("c2", "tap", "No.", isError = true)["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("No.", e["response"]!!.jsonObject["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesSpeechTranscriptsAndTurnEnd() {
        val pcm = Base64.getEncoder().encodeToString(byteArrayOf(5, 6))
        val events = GeminiLive.parse(
            obj(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$pcm"}}]},
                "inputTranscription":{"text":"open maps"},"outputTranscription":{"text":"Opening"},"turnComplete":true}}""",
            ),
        )
        assertEquals("open maps", (events.filterIsInstance<GeminiLive.Event.Heard>().single()).text)
        assertEquals("Opening", (events.filterIsInstance<GeminiLive.Event.Said>().single()).text)
        assertContentEquals(byteArrayOf(5, 6), events.filterIsInstance<GeminiLive.Event.Speech>().single().pcm)
        assertTrue(GeminiLive.Event.TurnDone in events)
    }

    @Test
    fun parsesSetupInterruptCallsCancelAndGoAway() {
        assertEquals(listOf<GeminiLive.Event>(GeminiLive.Event.Ready), GeminiLive.parse(obj("""{"setupComplete":{}}""")))
        assertEquals(listOf<GeminiLive.Event>(GeminiLive.Event.Interrupted), GeminiLive.parse(obj("""{"serverContent":{"interrupted":true}}""")))
        val call = GeminiLive.parse(obj("""{"toolCall":{"functionCalls":[{"id":"a1","name":"tap","args":{"id":"n3"}}]}}""")).single()
        assertIs<GeminiLive.Event.Call>(call)
        assertEquals("a1", call.id)
        assertEquals("n3", call.args["id"]!!.jsonPrimitive.content)
        val noArgs = GeminiLive.parse(obj("""{"toolCall":{"functionCalls":[{"id":"a2","name":"end_live"}]}}""")).single() as GeminiLive.Event.Call
        assertEquals(JsonObject(emptyMap()), noArgs.args)
        val cancel = GeminiLive.parse(obj("""{"toolCallCancellation":{"ids":["a1","a2"]}}""")).single()
        assertIs<GeminiLive.Event.Cancelled>(cancel)
        assertEquals(listOf("a1", "a2"), cancel.ids)
        assertEquals(listOf<GeminiLive.Event>(GeminiLive.Event.GoingAway), GeminiLive.parse(obj("""{"goAway":{"timeLeft":"10s"}}""")))
    }

    @Test
    fun blankTranscriptsAndUnknownMessagesGiveNothing() {
        assertTrue(GeminiLive.parse(obj("""{"serverContent":{"inputTranscription":{"text":"  "}}}""")).isEmpty())
        assertTrue(GeminiLive.parse(obj("""{"usageMetadata":{"totalTokenCount":5}}""")).isEmpty())
    }
}
