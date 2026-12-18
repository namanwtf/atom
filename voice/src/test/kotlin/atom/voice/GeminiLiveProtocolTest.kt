package atom.voice

import atom.core.llm.ToolSpec
import atom.voice.live.GeminiLive
import atom.voice.live.LiveEvent
import atom.voice.live.OpenAiRealtime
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
        val setup = GeminiLive.setupMessage("gemini-live", "Be brief.", listOf(tool))["setup"]!!.jsonObject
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
        // A tool without parameters (end_live) sends none: Gemini refuses an OBJECT with no properties.
        val bare = ToolSpec("end_live", "End", obj("""{"type":"object","properties":{}}"""))
        val fmt = ToolSpec("when", "At", obj("""{"type":"object","properties":{"t":{"type":"string","format":"uri"},"d":{"type":"string","format":"date-time"}}}"""))
        val decls = GeminiLive.setupMessage("m", "", listOf(bare, fmt))["setup"]!!.jsonObject["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertFalse("parameters" in decls[0].jsonObject)
        val props = decls[1].jsonObject["parameters"]!!.jsonObject["properties"]!!.jsonObject
        assertFalse("format" in props["t"]!!.jsonObject)
        assertEquals("date-time", props["d"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        // A model name that already has its prefix is not prefixed twice.
        assertEquals("models/m", GeminiLive.setupMessage("models/m", "", emptyList())["setup"]!!.jsonObject["model"]!!.jsonPrimitive.content)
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
        val r = GeminiLive.toolResponseMessage("c1", "tap", "Tapped.", isError = false)["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("c1", r["id"]!!.jsonPrimitive.content)
        assertEquals("Tapped.", r["response"]!!.jsonObject["result"]!!.jsonPrimitive.content)
        val e = GeminiLive.toolResponseMessage("c2", "tap", "No.", isError = true)["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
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
        assertEquals("open maps", (events.filterIsInstance<LiveEvent.Heard>().single()).text)
        assertEquals("Opening", (events.filterIsInstance<LiveEvent.Said>().single()).text)
        assertContentEquals(byteArrayOf(5, 6), events.filterIsInstance<LiveEvent.Speech>().single().pcm)
        assertTrue(LiveEvent.TurnDone in events)
    }

    @Test
    fun parsesSetupInterruptCallsCancelAndGoAway() {
        assertEquals(listOf<LiveEvent>(LiveEvent.Ready), GeminiLive.parse(obj("""{"setupComplete":{}}""")))
        assertEquals(listOf<LiveEvent>(LiveEvent.Interrupted), GeminiLive.parse(obj("""{"serverContent":{"interrupted":true}}""")))
        val call = GeminiLive.parse(obj("""{"toolCall":{"functionCalls":[{"id":"a1","name":"tap","args":{"id":"n3"}}]}}""")).single()
        assertIs<LiveEvent.Call>(call)
        assertEquals("a1", call.id)
        assertEquals("n3", call.args["id"]!!.jsonPrimitive.content)
        val noArgs = GeminiLive.parse(obj("""{"toolCall":{"functionCalls":[{"id":"a2","name":"end_live"}]}}""")).single() as LiveEvent.Call
        assertEquals(JsonObject(emptyMap()), noArgs.args)
        val cancel = GeminiLive.parse(obj("""{"toolCallCancellation":{"ids":["a1","a2"]}}""")).single()
        assertIs<LiveEvent.Cancelled>(cancel)
        assertEquals(listOf("a1", "a2"), cancel.ids)
        assertEquals(listOf<LiveEvent>(LiveEvent.GoingAway), GeminiLive.parse(obj("""{"goAway":{"timeLeft":"10s"}}""")))
    }

    @Test
    fun blankTranscriptsAndUnknownMessagesGiveNothing() {
        assertTrue(GeminiLive.parse(obj("""{"serverContent":{"inputTranscription":{"text":"  "}}}""")).isEmpty())
        assertTrue(GeminiLive.parse(obj("""{"usageMetadata":{"totalTokenCount":5}}""")).isEmpty())
    }

    // ---------------------------------------------------------------- OpenAI Realtime

    @Test
    fun openAiSetupUses24kPcmTurnDetectionAndTools() {
        val tool = ToolSpec("tap", "Tap", obj("""{"type":"object","properties":{"id":{"type":"string"}}}"""))
        val msg = OpenAiRealtime.setup("gpt-realtime", "Be brief.", listOf(tool)).single()
        assertEquals("session.update", msg["type"]!!.jsonPrimitive.content)
        val session = msg["session"]!!.jsonObject
        assertEquals("realtime", session["type"]!!.jsonPrimitive.content)
        val input = session["audio"]!!.jsonObject["input"]!!.jsonObject
        assertEquals("24000", input["format"]!!.jsonObject["rate"]!!.jsonPrimitive.content)
        assertEquals("semantic_vad", input["turn_detection"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val t = session["tools"]!!.jsonArray.single().jsonObject
        assertEquals("function", t["type"]!!.jsonPrimitive.content)
        assertEquals("tap", t["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiToolResultIsAnOutputItemThenANewResponse() {
        val (item, next) = OpenAiRealtime.toolResponse("call_1", "tap", "No.", isError = true)
        val i = item["item"]!!.jsonObject
        assertEquals("function_call_output", i["type"]!!.jsonPrimitive.content)
        assertEquals("call_1", i["call_id"]!!.jsonPrimitive.content)
        assertEquals("Error: No.", i["output"]!!.jsonPrimitive.content)
        assertEquals("response.create", next["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun openAiFrameIsADataUrlImage() {
        val content = OpenAiRealtime.frame(byteArrayOf(1))["item"]!!.jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("input_image", content["type"]!!.jsonPrimitive.content)
        assertTrue(content["image_url"]!!.jsonPrimitive.content.startsWith("data:image/jpeg;base64,"))
    }

    @Test
    fun openAiParsesCurrentAndBetaEventNames() {
        val pcm = Base64.getEncoder().encodeToString(byteArrayOf(7))
        assertIs<LiveEvent.Ready>(OpenAiRealtime.parse(obj("""{"type":"session.updated"}""")).single())
        for (t in listOf("response.output_audio.delta", "response.audio.delta")) {
            assertContentEquals(byteArrayOf(7), (OpenAiRealtime.parse(obj("""{"type":"$t","delta":"$pcm"}""")).single() as LiveEvent.Speech).pcm)
        }
        assertEquals("Hi", (OpenAiRealtime.parse(obj("""{"type":"response.output_audio_transcript.delta","delta":"Hi"}""")).single() as LiveEvent.Said).text)
        assertEquals("open maps", (OpenAiRealtime.parse(obj("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"open maps"}""")).single() as LiveEvent.Heard).text)
        assertIs<LiveEvent.Interrupted>(OpenAiRealtime.parse(obj("""{"type":"input_audio_buffer.speech_started"}""")).single())
        assertIs<LiveEvent.TurnDone>(OpenAiRealtime.parse(obj("""{"type":"response.done"}""")).single())
        val call = OpenAiRealtime.parse(obj("""{"type":"response.function_call_arguments.done","call_id":"c9","name":"tap","arguments":"{\"id\":\"n2\"}"}""")).single() as LiveEvent.Call
        assertEquals("c9", call.id)
        assertEquals("n2", call.args["id"]!!.jsonPrimitive.content)
        val bad = OpenAiRealtime.parse(obj("""{"type":"response.function_call_arguments.done","call_id":"c1","name":"tap","arguments":"not json"}""")).single() as LiveEvent.Call
        assertEquals(JsonObject(emptyMap()), bad.args)
    }

    @Test
    fun openAiOnlySomeErrorsEndTheSession() {
        val fatal = OpenAiRealtime.parse(obj("""{"type":"error","error":{"code":"invalid_api_key","message":"Bad key"}}""")).single() as LiveEvent.Problem
        assertTrue(fatal.fatal)
        assertEquals("Bad key", fatal.message)
        val minor = OpenAiRealtime.parse(obj("""{"type":"error","error":{"code":"response_cancel_not_active","message":"nothing"}}""")).single() as LiveEvent.Problem
        assertFalse(minor.fatal)
        assertTrue(OpenAiRealtime.parse(obj("""{"type":"rate_limits.updated"}""")).isEmpty())
    }
}
