package atom.app.e2e

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import atom.app.agent.LiveRun
import atom.app.data.EngineSelection
import atom.app.data.EntryKind
import atom.app.graph
import atom.app.service.TaskActionReceiver
import atom.core.llm.Role
import atom.core.ondevice.WakeModelsLoad
import atom.core.ondevice.WakeShapes
import atom.llm.cloud.DetectedCapabilities
import atom.llm.cloud.ModelConfig
import atom.llm.cloud.ProviderConfig
import atom.llm.cloud.ReasoningMode
import atom.llm.cloud.Wire
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug builds only (src/debug). The end-to-end task tests (tools/e2e/run.py, docs/TESTING.md) drive the app through
 * this provider over adb, so no screen has to be typed into:
 *
 * - `content call --uri content://<pkg>.e2e --method configure --arg '{"base_url": "...", "model": "...",
 *   "context_window": n, "extra_body": {...}, "titles": false}'` adds the "Local test model" provider
 *   (OpenAI-compatible, no key), selects it and finishes onboarding.
 * - `content read --uri content://<pkg>.e2e/state` prints a JSON dump of the runs (phase, tool calls, answer, errors),
 *   scheduled tasks, Linux and accessibility state.
 * - methods `clear`, `stop`, `approve`, `deny`, `linux_install`, `wake_models`, `fault` (see [call]).
 *
 * Only the shell (adb) and root uids, and the app itself, may use it.
 */
class E2eProvider : ContentProvider() {
    /** Tool names each run had, captured while it was active (the runner forgets them when it ends). */
    private val toolsByRun = ConcurrentHashMap<String, List<String>>()

    override fun onCreate(): Boolean = true

    private fun checkCaller() {
        val uid = Binder.getCallingUid()
        if (uid != SHELL_UID && uid != ROOT_UID && uid != Process.myUid()) throw SecurityException("e2e hook: adb only")
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        checkCaller()
        val ctx = context ?: error("no context")
        val graph = ctx.graph
        val result = Bundle()
        val message: String = when (method) {
            "configure" -> runBlocking(Dispatchers.IO) {
                // The options come as one JSON object in --arg: `content call --extra` cannot carry values with a
                // colon (URLs, JSON).
                val options = JSONObject(arg?.takeIf { it.isNotBlank() } ?: "{}")
                val baseUrl = options.optString("base_url").ifBlank { "http://10.0.2.2:8080/v1" }
                val model = options.optString("model").ifBlank { error("model is required") }
                val window = options.optInt("context_window", 0).takeIf { it > 0 }
                val name = options.optString("name").ifBlank { PROVIDER_NAME }
                // Merged into every request body (e.g. llama-server's {"return_progress":true}).
                val extraBody = options.optJSONObject("extra_body")?.toString().orEmpty()
                // A real model service for the real-app benchmark (bench.yml): its key, and whether it reads images.
                val apiKey = options.optString("api_key").ifBlank { null }
                val vision = options.optBoolean("vision", false)
                val models = listOf(
                    ModelConfig(
                        id = model,
                        displayName = model,
                        contextWindow = window,
                        reasoningMode = ReasoningMode.Off,
                        detected = DetectedCapabilities(contextWindow = window, vision = vision),
                    ),
                )
                val existing = graph.providers.get(PROVIDER_ID)
                val id = if (existing == null) {
                    graph.providers.add(
                        ProviderConfig(
                            id = PROVIDER_ID,
                            displayName = name,
                            wire = Wire.OpenAiChat,
                            baseUrl = baseUrl.trim().trimEnd('/'),
                            models = models,
                            defaultModel = model,
                            extraBody = extraBody,
                        ),
                    ).id
                } else {
                    graph.providers.update(PROVIDER_ID) {
                        it.copy(
                            displayName = name,
                            baseUrl = baseUrl.trim().trimEnd('/'),
                            models = models,
                            defaultModel = model,
                            extraBody = extraBody,
                            enabled = true,
                        )
                    }
                    PROVIDER_ID
                }
                graph.vault.setApiKey(id, apiKey)
                graph.settings.setSelection(EngineSelection.Cloud(id, model))
                graph.settings.setOnboarded()
                graph.settings.setReasoningByDefault(false)
                // Titles are a second model call per chat; on a CPU-only test server they only slow the run down.
                if (options.has("titles")) graph.settings.setAutoTitles(options.optBoolean("titles"))
                "configured provider=$id model=$model window=$window base=$baseUrl key=${apiKey != null} vision=$vision"
            }
            // No AI chosen, as on a new install; "configure" chooses the test model again.
            "selection_clear" -> runBlocking(Dispatchers.IO) {
                graph.settings.clearSelection()
                "cleared"
            }
            // Smart model routing: --arg '{"enabled": true, "light_name": "Smart light"}' adds a second model to the
            // test provider (the same server, so the run works) and sets it as LIGHT and the provider's default
            // model as STRONG. {"enabled": false} turns Smart mode off again. No on-device language model is
            // installed on the CI emulator (the pack only carries the wake-word models), so LIGHT is a cloud model.
            "smart" -> runBlocking(Dispatchers.IO) {
                val options = JSONObject(arg?.takeIf { it.isNotBlank() } ?: "{}")
                val enabled = options.optBoolean("enabled", true)
                val provider = graph.providers.get(PROVIDER_ID) ?: return@runBlocking "error: call configure first"
                if (!enabled) {
                    graph.settings.setSmartEnabled(false)
                    return@runBlocking "smart off"
                }
                val lightName = options.optString("light_name").ifBlank { LIGHT_MODEL_NAME }
                val strongModel = provider.defaultModel ?: return@runBlocking "error: no default model"
                val strongConfig = provider.models.firstOrNull { it.id == strongModel }
                if (provider.models.none { it.id == LIGHT_MODEL_ID }) {
                    graph.providers.update(PROVIDER_ID) {
                        it.copy(
                            models = it.models + ModelConfig(
                                id = LIGHT_MODEL_ID,
                                displayName = lightName,
                                contextWindow = strongConfig?.contextWindow,
                                reasoningMode = ReasoningMode.Off,
                                detected = DetectedCapabilities(contextWindow = strongConfig?.contextWindow, vision = false),
                            ),
                        )
                    }
                }
                graph.settings.setSmartLight(EngineSelection.Cloud(PROVIDER_ID, LIGHT_MODEL_ID))
                graph.settings.setSmartStrong(EngineSelection.Cloud(PROVIDER_ID, strongModel))
                graph.settings.setSmartEnabled(true)
                "smart on light=$LIGHT_MODEL_ID strong=$strongModel"
            }
            "clear" -> {
                graph.tasks.liveRuns.value.values.filter { !it.active }.forEach { graph.tasks.clearFinished(it.conversation.id) }
                "cleared"
            }
            // "Show me how": ends the step waiting on screen as the user's words would ([arg]); "true" when one waited.
            "guide_interrupt" -> atom.ui.feature.GuideMarks.interrupt(arg).toString()
            "stop" -> {
                // The same broadcast the running-task notification's Stop button sends.
                val intent = Intent(ctx, TaskActionReceiver::class.java)
                    .setAction(if (arg.isNullOrBlank()) TaskActionReceiver.ACTION_STOP_ALL else TaskActionReceiver.ACTION_STOP)
                if (!arg.isNullOrBlank()) intent.putExtra(TaskActionReceiver.EXTRA_CONVERSATION_ID, arg)
                ctx.sendBroadcast(intent)
                "stop sent"
            }
            "approve", "deny" -> {
                val id = arg?.toLongOrNull() ?: graph.tasks.liveRuns.value.values.firstNotNullOfOrNull { it.pending?.id }
                if (id == null) {
                    "nothing pending"
                } else {
                    graph.tasks.answer(id, approved = method == "approve")
                    "$method $id"
                }
            }
            // --arg Alpine | Debian, optionally ":minimal": the first base-tools group plus python3 instead of all
            // base tools (enough for the terminal scenarios; the emulator runs PRoot through arm64 translation).
            "linux_install" -> {
                val env = atom.linux.LinuxEnv.get(ctx)
                val (name, option) = (arg ?: "Alpine").split(':', limit = 2).let { it[0] to it.getOrNull(1) }
                val distro = atom.linux.Distro.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: atom.linux.Distro.Alpine
                val minimal = option.equals("minimal", ignoreCase = true)
                env.install(distro, toolBatches = if (minimal) setOf("core", "python3") else null)
                "linux install queued: $distro" + if (minimal) " (minimal tools)" else ""
            }
            // Runs one of the app's tools directly, the way the agent would, without a model: for checks that must
            // not depend on what a small test model decides (e.g. creating a scheduled task for the battery checks).
            // --arg '{"name": "scheduled_task_create", "args": {...}}'
            "run_tool" -> runBlocking(Dispatchers.Default) {
                val spec = JSONObject(arg ?: "{}")
                val name = spec.optString("name")
                // The screen tools (read_screen, tap...) too, for checks of what they do on the emulator's screen.
                val tool = atom.app.feature.Features.all.flatMap { f -> runCatching { f.tools(ctx) }.getOrDefault(emptyList()) }
                    .firstOrNull { it.spec.name == name }
                    ?: atom.device.DeviceTools.create(ctx, graph.shell()).firstOrNull { it.spec.name == name }
                    // The linked computer's tools (computer_*), while one is connected.
                    ?: atom.app.linked.LinkedService.computerTools().firstOrNull { it.spec.name == name }
                if (tool == null) {
                    "no tool $name"
                } else {
                    val args = kotlinx.serialization.json.Json.parseToJsonElement(spec.optJSONObject("args")?.toString() ?: "{}")
                        as kotlinx.serialization.json.JsonObject
                    // "confirm": false answers No to any question the call asks; each question is listed after the result.
                    val yes = spec.optBoolean("confirm", true)
                    val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
                    val toolCtx = object : atom.core.tool.ToolContext {
                        override val taskId: String = "e2e-" + System.currentTimeMillis()
                        override suspend fun confirm(action: String): Boolean {
                            asked += action
                            return yes
                        }
                    }
                    val r = tool.run(args, toolCtx)
                    (if (r.isError) "error: " else "ok: ") + r.text.take(if (name == "read_screen") 3_000 else 600) +
                        asked.joinToString("") { "\n[asked: $it]" }
                }
            }
            // ATOM's AI for other apps (Cosmos Link), driven through the real bound service: --arg '{"op": "clear"}'
            // forgets every decision, pending question and log row; '{"op": "call", "request": "<JSON-RPC>"}' binds
            // CosmosLinkService like an outside app and sends the request with ATOM itself as the caller (the adb
            // shell's identity is set aside, so the service reads ATOM's own package and key); '{"op": "log"}' gives
            // the call log, newest first. The call and log answers are base64 of their JSON.
            "cosmos_self" -> {
                val spec = JSONObject(arg ?: "{}")
                when (spec.optString("op")) {
                    "clear" -> {
                        ctx.getSharedPreferences("atom4_link", android.content.Context.MODE_PRIVATE).edit().clear().commit()
                        "cleared"
                    }
                    // JSON answers come back in base64: `content call` prints the result cut at its first comma.
                    "log" -> b64(
                        kotlinx.serialization.json.Json.encodeToString(
                            kotlinx.serialization.builtins.ListSerializer(atom.app.link.LinkCallers.Row.serializer()),
                            atom.app.link.LinkCallers.log(ctx),
                        ),
                    )
                    "call" -> b64(cosmosCall(ctx, spec.optString("request")))
                    else -> error("op is clear, call or log")
                }
            }
            // Engram's worker calls (agent.prepare, agent.prepared, agent.act, agent.status), sent the way Engram sends
            // them: as the app of the suite, after the person's decision. The phone test has no Engram to send them, so
            // this hook hands --arg '<JSON-RPC request>' to the same handler and worker the service uses for Engram.
            // The answer comes back in base64 of its JSON.
            "engram_agent" -> runBlocking(Dispatchers.IO + atom.app.link.LinkServing(atom.app.link.EngramMemory.PACKAGE)) {
                val backend = atom.app.link.AtomAi(ctx)
                b64(
                    atom.app.link.CosmosAi.handle(
                        raw = arg.orEmpty(),
                        backend = backend,
                        version = "e2e",
                        allowed = {},
                        agent = atom.app.link.AgentLinkHost.worker(ctx, atom.app.link.EngramMemory.PACKAGE, backend),
                        suite = {},
                    ),
                )
            }
            // "Hey Atom" on or off, the way the Speech settings switch sets it (screen-off listening off; listening
            // while charging as the settings say, off by default). "charging_on" / "charging_off" flip the "While
            // charging" switch; "pause" and "listen_now" are the listening notification's two buttons.
            "hey_atom" -> when (arg?.lowercase()) {
                "charging_on", "charging_off" -> {
                    val charging = arg.equals("charging_on", ignoreCase = true)
                    atom.voice.speech.Speech.update { it.copy(wakeWhileCharging = charging) }
                    atom.voice.Wake.setEnabled(ctx, atom.voice.Wake.state.value !is atom.voice.WakeState.Off, atom.voice.WakePolicy(listenWhileCharging = charging))
                    "while charging ${if (charging) "on" else "off"}"
                }
                "pause" -> { atom.voice.Wake.pauseForAnHour(); "paused for an hour" }
                "listen_now" -> { atom.voice.Wake.listenNow(); "listening again" }
                else -> {
                    val on = arg.equals("on", ignoreCase = true)
                    runBlocking(Dispatchers.IO) { graph.settings.setHeyAtom(on) }
                    if (!on) atom.voice.speech.Speech.update { it.copy(wakePausedUntil = 0L) }
                    atom.voice.Wake.setEnabled(ctx, on, atom.voice.WakePolicy(listenWhileCharging = atom.voice.speech.Speech.config.value.wakeWhileCharging))
                    "hey atom ${if (on) "on" else "off"}"
                }
            }
            // The "Hey ATOM" overlay, driven the way the wake-word service drives it but without a microphone:
            // --arg '{"event": "wake"}', then "level" (value 0..1), "partial" / "final" (text), "missed" or "cancel".
            // "final" runs the command in place as a real one does. "sample" shows one stage with sample content
            // for screenshots ({"event": "sample", "stage": "working", "words": "...", "detail": "..."}).
            "hey_overlay" -> runBlocking(Dispatchers.Main) { heyOverlay(JSONObject(arg?.takeIf { it.isNotBlank() } ?: "{}")) }
            // A busy, colourful wallpaper ("busy") for the overlay's glass shots, or the default one again ("clear").
            "wallpaper" -> {
                val wm = android.app.WallpaperManager.getInstance(ctx)
                if (arg == "clear") {
                    runCatching { wm.clear() }.fold({ "wallpaper cleared" }, { "error: ${it.message}" })
                } else {
                    runCatching { wm.setBitmap(busyWallpaper(ctx)) }.fold({ "wallpaper set" }, { "error: ${it.message}" })
                }
            }
            // Loads every "Hey Atom" model stage from the installed on-device AI pack the way a listening session
            // does, runs each once on silence and closes them again: "ok: ..." with the output sizes and the score,
            // or the load or inference error.
            "wake_models" -> runBlocking(Dispatchers.IO) { wakeModelsCheck() }
            // "Teach ATOM your voice" from recordings (the emulator has no voice): "voice_teach" --arg "a.wav|b.wav|..."
            // teaches from WAVs under files/; "voice_wake" --arg "c.wav" (--extra loud:b:true: as if a video played)
            // says whether that recording would wake "Hey ATOM" now; "voice_forget" forgets the taught voice.
            "voice_teach" -> runBlocking(Dispatchers.IO) {
                val takes = arg.orEmpty().split('|').filter { it.isNotBlank() }.map { atom.voice.YourVoiceCheck.pcm(voiceFile(ctx, it).readBytes()) }
                atom.voice.YourVoiceCheck.teach(ctx, takes)
            }
            "voice_wake" -> runBlocking(Dispatchers.IO) {
                atom.voice.YourVoiceCheck.wake(ctx, atom.voice.YourVoiceCheck.pcm(voiceFile(ctx, arg.orEmpty()).readBytes()), extras?.getBoolean("loud") == true)
            }
            "voice_forget" -> {
                atom.voice.YourVoice.forget(ctx)
                "forgotten"
            }
            // Settings → Background virtual display, set the way its switch sets it (--arg on|off): with Shizuku the
            // hidden screen only serves once the user has switched it on themselves.
            "background" -> {
                val on = arg.equals("on", ignoreCase = true)
                atom.vdisplay.system.SystemPrefs.get(ctx).setBackgroundDisplay(on)
                if (!on) atom.vdisplay.route.DisplayRouter.release()
                "background ${if (on) "on" else "off"}"
            }
            // Shizuku: "shizuku" prints its state (Ready, NotRunning, TooOld, NoPermission); "shizuku_request" shows
            // Shizuku's own permission dialog, which the test answers on screen.
            "shizuku" -> runBlocking(Dispatchers.IO) { atom.device.Shells.shizukuState().name }
            "shizuku_request" -> {
                graph.appScope.launch { atom.device.Shells.requestShizuku() }
                "requested"
            }
            "state" -> {
                result.putString("json", state().toString())
                "ok"
            }
            // Linked devices: "linked_pair" --arg <the atom-link:1?... text a QR code would carry> pairs as a scan
            // would; "linked_allow" --arg "group|on|off"; "linked_state" prints each computer and how it is linked.
            "linked_pair" -> runBlocking(Dispatchers.IO) {
                val code = atom.linked.PairingCode.parse(arg.orEmpty())
                if (code == null) "not a code" else runCatching { "paired " + atom.app.linked.E2eLinked.pair(ctx, code) }.getOrElse { "failed: ${it.message}" }
            }
            "linked_allow" -> {
                val (group, on) = arg.orEmpty().split('|').let { it.getOrElse(0) { "" } to (it.getOrNull(1) == "on") }
                atom.app.linked.E2eLinked.allow(ctx, group, on)
            }
            "linked_state" -> atom.app.linked.E2eLinked.state(ctx)
            "linked_clear" -> atom.app.linked.E2eLinked.clear(ctx)
            // Fault injection for the verify-and-recover checks: the next N tap attempts are reported as made but
            // not delivered (--arg N; 0 turns it off). See atom.device.screen.ActionFaults.
            // App rules: "app_rule" --arg "package|label|never|ask|off" sets or clears one rule; "app_hidden" prints the
            // never-use rule the screen falls under now ("none" when nothing on it is blocked).
            "app_rule" -> {
                val parts = arg.orEmpty().split('|')
                val rule = atom.device.apps.AppRules.Rule.entries.firstOrNull { it.key == parts.getOrNull(2) }
                atom.device.apps.AppRules.set(parts.getOrNull(0).orEmpty(), parts.getOrNull(1).orEmpty(), rule)
                "rule ${parts.getOrNull(0)} ${rule?.key ?: "off"}"
            }
            "app_hidden" -> runBlocking { atom.device.apps.AppRules.hiddenNow() ?: "none" }
            "fault" -> {
                atom.device.screen.ActionFaults.missTaps = arg?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                "missTaps=${atom.device.screen.ActionFaults.missTaps}"
            }
            // Today: "today_sample" with --arg on|off swaps the phone's data for clearly fake sample data (screenshots);
            // "today" prints what Today shows now (the brief's line and the chats waiting); "today_brief" posts the
            // morning brief now.
            "today_sample" -> {
                val on = !arg.equals("off", ignoreCase = true)
                atom.app.debug.TodaySample.on(on)
                atom.app.today.TodayWidgets.refresh(ctx)
                "today sample ${if (on) "on" else "off"}"
            }
            // "today_story" --arg off turns the day's story off and forgets it (it is switched on from the Today screen).
            "today_story" -> {
                if (arg.equals("off", ignoreCase = true)) atom.app.today.DayStories.turnOff(ctx) else atom.app.today.TodayPrefs(ctx).storyOn = true
                "today story ${atom.app.today.TodayPrefs(ctx).storyOn}"
            }
            // The model's last story reply, on one line without commas (the runner reads up to the first comma).
            "today_reply" -> atom.app.today.DayStories.lastReply.orEmpty().replace(",", ";").replace("\n", " / ").take(1500).ifEmpty { "none" }
            "today" -> runBlocking(Dispatchers.IO) {
                val (_, m) = atom.app.today.TodaySource.model(ctx)
                // Chats first, without previews: the e2e runner reads the result up to the first comma.
                "chats=" + m.messages.joinToString("; ") { "${it.person} @ ${it.app}" } + " | apps=" + m.apps.joinToString("; ") { "${it.app} (${it.count})" } +
                    " | story=" + atom.app.today.DayStories.cached(ctx).joinToString("; ") { "[${it.app}] ${it.text}".replace(',', ' ') } +
                    " | bookings=" + m.bookings.joinToString("; ") { it.title.replace(',', ' ') } +
                    " | asks=" + m.asks.joinToString("; ") { it.person.replace(',', ' ') } +
                    " | clashes=" + m.clashes.joinToString("; ") { "${it.first} / ${it.second}".replace(',', ' ') } +
                    " | reminders=" + atom.app.today.TodayPrefs(ctx).reminders.size + " | " + atom.app.today.BriefText.title(m).replace(',', ';')
            }
            // Posts every reminder set from "Asked of you" now, as if its time had come.
            "today_remind_now" -> {
                atom.app.today.TodayReminders.postDue(ctx, Long.MAX_VALUE / 2)
                atom.app.today.TodayAlarms.sync(ctx)
                "reminders left ${atom.app.today.TodayPrefs(ctx).reminders.size}"
            }
            "today_brief" -> runBlocking(Dispatchers.IO) {
                atom.app.today.MorningBrief.post(ctx)
                "brief posted"
            }
            // Learned steps: "learned_seed" saves one made-up routine (as if a checked task had taught it), "learned"
            // prints how many are kept and their requests, "learned_clear" forgets them all.
            "learned_seed" -> {
                val file = atom.app.agent.LearnedSteps.file(ctx)
                val r = atom.app.agent.LearnedSteps.Routine(
                    words = listOf("e2e", "clock", "timer"),
                    apps = listOf("Clock"),
                    steps = listOf("open the app Clock", "tap \"Timer\"", "tap \"Start\""),
                    savedAt = System.currentTimeMillis(),
                    request = "E2E open Clock and start a timer",
                    // As if the last run with these steps had failed: Settings marks it.
                    misses = 1,
                )
                synchronized(atom.app.agent.LearnedSteps.lock) {
                    atom.app.agent.LearnedSteps.save(file, atom.app.agent.LearnedSteps.add(atom.app.agent.LearnedSteps.load(file), r))
                }
                "seeded"
            }
            // A routine for the Settings tap task, as a checked run would have taught it: the next same request
            // replays it without the model ("learned_seed_settings").
            "learned_seed_settings" -> {
                val file = atom.app.agent.LearnedSteps.file(ctx)
                val request = arg ?: "Open the Settings app and tap Network & internet."
                val r = atom.app.agent.LearnedSteps.Routine(
                    words = atom.app.agent.LearnedSteps.words(request),
                    apps = listOf("Settings"),
                    steps = listOf("open the app Settings", "tap \"Network & internet\""),
                    savedAt = System.currentTimeMillis(),
                    request = request,
                )
                synchronized(atom.app.agent.LearnedSteps.lock) {
                    atom.app.agent.LearnedSteps.save(file, atom.app.agent.LearnedSteps.add(atom.app.agent.LearnedSteps.load(file), r))
                }
                "seeded"
            }
            // Steps learned for "Open Settings and search for Battery", kept with a blank for what was searched, so a
            // request of the same shape with another word runs them with that word filled in ("learned_seed_blank").
            "learned_seed_blank" -> {
                val file = atom.app.agent.LearnedSteps.file(ctx)
                val request = "Open Settings and search for Battery"
                val r = atom.app.agent.LearnedSteps.Routine(
                    words = atom.app.agent.LearnedSteps.words(request),
                    apps = listOf("Settings"),
                    steps = listOf("open the app Settings", "tap \"Search settings\"", "type the text"),
                    savedAt = System.currentTimeMillis(),
                    request = request,
                    template = "Open Settings and search for {1}",
                    filled = listOf("open the app Settings", "tap \"Search settings\"", "type {1}"),
                )
                synchronized(atom.app.agent.LearnedSteps.lock) {
                    atom.app.agent.LearnedSteps.save(file, atom.app.agent.LearnedSteps.add(atom.app.agent.LearnedSteps.load(file), r))
                }
                "seeded"
            }
            // The line a shared routine's message ends in, for the newest kept routine ("routine_share").
            "routine_share" -> atom.app.agent.LearnedSteps.all(ctx).firstOrNull()?.let { r ->
                atom.app.agent.RoutineShare.message(r, "e2e").lineSequence().last { it.startsWith(atom.app.agent.RoutineShare.MARK) }
            } ?: "none"
            "learned_shared" -> atom.app.agent.LearnedSteps.all(ctx).count { it.shared }.toString()
            // Forgets every learned routine, so a scenario starts without hints another one left.
            "learned_clear" -> {
                atom.app.agent.LearnedSteps.clear(ctx)
                "cleared"
            }
            "learned" -> atom.app.agent.LearnedSteps.all(ctx).let { all ->
                "count=${all.size} | " + all.joinToString("; ") { atom.app.agent.LearnedSteps.title(it) }.replace(',', ' ')
            }
            // Reading text in pictures: "picture_text_on" switches it on (downloads the models), "picture_text_state"
            // prints the state, "picture_text" --arg WORDS draws WORDS as a picture and reads it back on the phone.
            "picture_text_on" -> {
                atom.app.ondevice.TextReading.enable()
                "picture text enabling"
            }
            "picture_text_state" -> atom.app.ondevice.TextReading.state.value.let { st ->
                when (st) {
                    is atom.app.ondevice.TextReading.State.Downloading -> "Downloading ${st.done}/${st.total}"
                    is atom.app.ondevice.TextReading.State.Failed -> "Failed ${st.reason.replace(',', ' ')}"
                    else -> st.javaClass.simpleName
                }
            }
            "picture_text" -> runBlocking(Dispatchers.Default) {
                val words = arg?.takeIf { it.isNotBlank() } ?: "ATOM READS 2468"
                val bitmap = android.graphics.Bitmap.createBitmap(1080, 2400, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.WHITE)
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.BLACK
                    textSize = 72f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                canvas.drawText(words, 120f, 1200f, paint)
                val started = System.nanoTime()
                // A slow test machine gets longer than a phone's budget; the stats show how long each stage took.
                val lines = atom.app.ondevice.TextReading.readNow(bitmap, budgetMs = 120_000)
                val ms = (System.nanoTime() - started) / 1_000_000
                bitmap.recycle()
                if (lines == null) {
                    "not ready"
                } else {
                    ("read in $ms ms: " + lines.joinToString(" | ") { "${it.text} @${it.centerX};${it.centerY}" } +
                        " || " + atom.app.ondevice.TextReading.lastStats()).replace(',', ' ')
                }
            }
            else -> "unknown method $method"
        }
        result.putString("result", message)
        return result
    }

    /** A loud red pattern of circles and stripes, the kind of wallpaper the glass must stay readable over. */
    private fun busyWallpaper(ctx: android.content.Context): android.graphics.Bitmap {
        val m = ctx.resources.displayMetrics
        val w = m.widthPixels.coerceAtLeast(1)
        val h = m.heightPixels.coerceAtLeast(1)
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(0xFFC2185B.toInt())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val colors = intArrayOf(0xFFFFEB3B.toInt(), 0xFFFFFFFF.toInt(), 0xFF00BCD4.toInt(), 0xFF8E0000.toInt(), 0xFFFF6F00.toInt(), 0xFF111111.toInt())
        for (i in 0 until 14) {
            paint.color = colors[i % colors.size]
            canvas.save()
            canvas.rotate(i * 17f, w / 2f, h / 2f)
            canvas.drawRect(-w.toFloat(), h * (i / 14f), 2f * w, h * (i / 14f) + h / 40f, paint)
            canvas.restore()
        }
        for (i in 0 until 26) {
            paint.color = colors[(i * 5) % colors.size]
            paint.alpha = 220
            val r = (w / 14f) * (1 + (i * 37) % 5)
            canvas.drawCircle(((i * 197) % w).toFloat(), ((i * 331) % h).toFloat(), r, paint)
        }
        return bitmap
    }

    private fun heyOverlay(spec: JSONObject): String {
        val overlay = atom.overlay.hey.HeyAtomOverlay
        val presenter = atom.voice.Wake.presenter ?: return "error: no presenter installed"
        val text = spec.optString("text")
        return when (val event = spec.optString("event")) {
            // A new conversation, unless "continue" is true: then it continues the last one, as "Hey ATOM" does within
            // a few minutes of it.
            "wake" -> {
                if (!spec.optBoolean("continue")) overlay.forgetConversation()
                "wake shown=${presenter.onWake()}"
            }
            "new_chat" -> {
                overlay.newChat()
                "new chat"
            }
            "level" -> {
                presenter.onLevel(spec.optDouble("value", 0.5).toFloat())
                "level"
            }
            "partial" -> {
                presenter.onPartial(text)
                "partial"
            }
            "final" -> "final taken=${presenter.onCommand(text)}"
            "missed" -> {
                presenter.onMissed()
                "missed"
            }
            "cancel" -> {
                overlay.cancel()
                "cancelled"
            }
            // Back, a swipe down or a tap outside the panel.
            "close" -> {
                overlay.close()
                "closed"
            }
            // The chat bar: "type" taps its field, "send" its Send (with "text", or what was typed), "listen" its mic.
            "type" -> {
                overlay.startTyping()
                "typing"
            }
            "send" -> "send taken=${overlay.send(text.ifBlank { overlay.describe()["draft"] as? String ?: "" })}"
            "listen" -> "listen started=${overlay.listenAgain()}"
            "sample" -> {
                val shown = overlay.showSample(
                    spec.optString("stage"),
                    words = spec.optString("words").takeIf { it.isNotBlank() },
                    detail = spec.optString("detail").takeIf { it.isNotBlank() },
                    level = spec.optDouble("level", 0.55).toFloat(),
                    app = spec.optString("app").takeIf { it.isNotBlank() },
                )
                "sample ${spec.optString("stage")} shown=$shown"
            }
            else -> "unknown event $event"
        } + " stage=${overlay.stageName}"
    }

    private fun b64(text: String): String =
        android.util.Base64.encodeToString(text.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)

    /** Binds ATOM's Cosmos Link service the way another app does and sends [request] with ATOM as the calling app. */
    private fun cosmosCall(ctx: android.content.Context, request: String): String {
        val latch = java.util.concurrent.CountDownLatch(1)
        var service: io.github.namanwtf.cosmos.ICosmosProvider? = null
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, binder: android.os.IBinder?) {
                service = io.github.namanwtf.cosmos.ICosmosProvider.Stub.asInterface(binder)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: android.content.ComponentName?) {}
        }
        val intent = Intent("io.github.namanwtf.cosmos.action.LINK").setPackage(ctx.packageName)
        if (!ctx.bindService(intent, connection, android.content.Context.BIND_AUTO_CREATE)) return "error: not bound"
        try {
            if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) return "error: bind timed out"
            val provider = service ?: return "error: no service"
            // Inside this provider call the caller is the adb shell; set that aside so the service reads ATOM's own UID.
            val token = Binder.clearCallingIdentity()
            try {
                return provider.call(request).orEmpty()
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        } finally {
            runCatching { ctx.unbindService(connection) }
        }
    }

    private fun heyOverlayState(): JSONObject {
        val described = runCatching { runBlocking(Dispatchers.Main) { atom.overlay.hey.HeyAtomOverlay.describe() } }.getOrNull()
        return JSONObject().apply { described?.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }
    }

    /** A plain relative path inside files/ (the test writes its recordings there with run-as). */
    private fun voiceFile(ctx: android.content.Context, rel: String): File {
        val parts = rel.split('/')
        require(parts.isNotEmpty() && parts.none { it.isEmpty() || it == "." || it == ".." }) { "bad path" }
        return File(ctx.filesDir, rel)
    }

    private fun wakeModelsCheck(): String {
        val engines = atom.app.ondevice.OnDevicePack.engines() ?: return "error: the on-device AI pack is not loaded"
        val path = atom.app.ondevice.OnDevicePack.loadedPath() ?: return "error: the on-device AI pack is not loaded"
        val models = when (val load = engines.wakeModels(path)) {
            is WakeModelsLoad.Failed -> return "error: ${load.reason}"
            is WakeModelsLoad.Ok -> load.models
        }
        return try {
            val mel = FloatArray(WakeShapes.MEL_FRAMES_PER_CHUNK * WakeShapes.MEL_BINS)
            models.melspectrogram(FloatArray(WakeShapes.MEL_INPUT_SAMPLES), mel)
            val embedding = FloatArray(WakeShapes.EMBEDDING_DIM)
            models.embedding(FloatArray(WakeShapes.MEL_WINDOW_FRAMES * WakeShapes.MEL_BINS), embedding)
            val score = models.classify(FloatArray(models.classifierFrames * WakeShapes.EMBEDDING_DIM))
            val finite = mel.all { it.isFinite() } && embedding.all { it.isFinite() } && score.isFinite()
            val summary = "melspectrogram ${mel.size} values; embedding ${embedding.size} values; " +
                "classifier ${models.classifierFrames} frames; score on silence $score"
            if (finite && score in 0f..1f) "ok: $summary" else "error: output out of range: $summary"
        } catch (e: Throwable) {
            "error: inference failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            models.close()
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        checkCaller()
        val ctx = context ?: error("no context")
        val dir = File(ctx.cacheDir, "e2e").apply { mkdirs() }
        // content://<authority>/plain/<path under files/>: that file opened from its at-rest seal (empty when it is
        // missing), so tests can check what was saved. Only plain relative paths inside files/ are accepted.
        val segments = uri.pathSegments
        if (segments.firstOrNull() == "plain") {
            val rel = segments.drop(1)
            require(rel.isNotEmpty() && rel.none { it.isEmpty() || it == "." || it == ".." }) { "bad path" }
            val source = File(ctx.filesDir, rel.joinToString("/"))
            val out = File(dir, "plain.txt")
            out.writeText(if (source.isFile) runCatching { atom.core.io.AtRest.readText(source) }.getOrDefault("") else "")
            return ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val file = File(dir, "state.json")
        file.writeText(state().toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        checkCaller()
        return MatrixCursor(arrayOf("json")).apply { addRow(arrayOf(state().toString())) }
    }

    private fun guideMark(m: atom.ui.feature.GuideMarks.Mark?): Any = m?.let {
        JSONObject().put("left", it.left).put("top", it.top).put("right", it.right).put("bottom", it.bottom)
            .put("label", it.label ?: JSONObject.NULL).put("caption", it.caption).put("step", it.step).put("seq", it.seq)
    } ?: JSONObject.NULL

    private fun guideState(): JSONObject {
        val g = atom.ui.feature.GuideMarks
        return JSONObject().put("shown", g.shown).put("stepsDone", g.stepsDone).put("interrupted", g.interrupted)
            .put("mark", guideMark(g.mark.value)).put("last", guideMark(g.last)).put("lastEnd", g.lastEnd ?: JSONObject.NULL).put("lastHandOffMs", g.lastHandOffMs)
    }

    private fun state(): JSONObject {
        val ctx = context ?: error("no context")
        val graph = ctx.graph
        val runs = graph.tasks.liveRuns.value.values.sortedBy { it.startedAt }
        runs.filter { it.active }.forEach { run ->
            val names = graph.tasks.toolsOf(run.runId).map { it.spec.name }
            if (names.isNotEmpty()) toolsByRun[run.runId] = names
        }
        val settings = runBlocking(Dispatchers.IO) { graph.settings.current() }
        return JSONObject().apply {
            put("now", System.currentTimeMillis())
            // "Show where ATOM taps": whether the run overlay listens for taps now, and how many it was shown.
            put("tapPointer", JSONObject().put("listening", atom.ui.feature.TapPointer.listening).put("aims", atom.ui.feature.TapPointer.aims))
            // "Show me how": the step ringed on screen now (and the last one), and how many were shown, done and cut short.
            put("guide", guideState())
            put("selection", settings.selection?.toString() ?: JSONObject.NULL)
            put("onboarded", settings.onboarded)
            put(
                "smart",
                JSONObject().put("enabled", settings.smart.enabled).put("ready", settings.smart.ready)
                    .put("light", settings.smart.light?.toString() ?: JSONObject.NULL)
                    .put("strong", settings.smart.strong?.toString() ?: JSONObject.NULL),
            )
            put("accessibility", runCatching { atom.device.Accessibility.connected.value }.getOrDefault(false))
            put("linux", runCatching { atom.linux.LinuxEnv.get(ctx).state.value.toString() }.getOrDefault("unknown"))
            put("runs", JSONArray().apply { runs.forEach { put(runJson(it)) } })
            put("scheduledTasks", scheduledTasks())
            put("wake", runCatching { atom.voice.Wake.state.value.toString() }.getOrDefault("unknown"))
            put("heyOverlay", heyOverlayState())
            put("screenWait", atom.ui.feature.ScreenWait.tasks.value.isNotEmpty())
            put("packReady", runCatching { atom.app.ondevice.OnDevicePack.ready.value }.getOrDefault(false))
            put("systemEventReceiver", componentState("atom.automation.system.SystemEventReceiver"))
            put("notificationHistory", notificationHistory())
        }
    }

    private fun runJson(run: LiveRun): JSONObject {
        val graph = context!!.graph
        val messages = run.conversation.messages
        val calls = JSONArray()
        val transcript = JSONArray()
        messages.forEachIndexed { i, m ->
            val msg = m.message
            transcript.put(
                JSONObject().apply {
                    put("role", msg.role.name)
                    put("kind", m.kind.name)
                    put("hidden", m.hidden)
                    put("isError", m.isError)
                    put("text", msg.text.take(TEXT_CAP))
                    if (msg.toolCalls.isNotEmpty()) put("toolCalls", JSONArray(msg.toolCalls.map { it.name }))
                    if (msg.toolName != null) put("toolName", msg.toolName)
                },
            )
            if (msg.role != Role.Assistant) return@forEachIndexed
            msg.toolCalls.forEach { call ->
                val result = messages.drop(i + 1).firstOrNull { it.message.role == Role.Tool && it.message.toolCallId == call.id }
                calls.put(
                    JSONObject().apply {
                        put("name", call.name)
                        put("args", call.argumentsJson.take(ARGS_CAP))
                        put("result", result?.message?.text?.take(RESULT_CAP) ?: JSONObject.NULL)
                        put("isError", result?.isError ?: false)
                        put("durationMs", result?.durationMs ?: JSONObject.NULL)
                    },
                )
            }
        }
        val answer = messages.lastOrNull { it.message.role == Role.Assistant && it.message.toolCalls.isEmpty() && it.kind == EntryKind.Message }
        val saved = runCatching { runBlocking(Dispatchers.IO) { graph.conversations.load(run.conversation.id) } }.getOrNull()
        return JSONObject().apply {
            put("conversationId", run.conversation.id)
            put("runId", run.runId)
            put("title", run.conversation.title)
            put("source", run.source.name)
            put("phase", run.phase.name)
            put("active", run.active)
            put("outcome", run.outcome?.name ?: JSONObject.NULL)
            put("error", run.error ?: JSONObject.NULL)
            put("notice", run.notice ?: JSONObject.NULL)
            put("engine", run.engineLabel ?: JSONObject.NULL)
            put("startedAt", run.startedAt)
            put("currentTool", run.currentTool ?: JSONObject.NULL)
            put("compacting", run.compacting)
            put("inputTokens", run.inputTokens)
            put("outputTokens", run.outputTokens)
            put("streamText", run.stream.text.take(TEXT_CAP))
            put(
                "pending",
                run.pending?.let {
                    JSONObject().put("id", it.id).put("action", it.action.take(TEXT_CAP))
                        .put("reason", it.reason ?: JSONObject.NULL).put("taskGrantable", it.taskGrantable)
                } ?: JSONObject.NULL,
            )
            put("finalText", run.finalText ?: answer?.message?.text ?: JSONObject.NULL)
            put(
                "verdict",
                run.verdict?.let { JSONObject().put("status", it.status.name).put("evidence", it.evidence.take(TEXT_CAP)) } ?: JSONObject.NULL,
            )
            put("toolCalls", calls)
            put("messages", transcript)
            put("availableTools", JSONArray(toolsByRun[run.runId].orEmpty()))
            put("savedMessages", saved?.messages?.size ?: JSONObject.NULL)
            put("savedNotices", JSONArray(saved?.messages.orEmpty().filter { it.kind == EntryKind.Notice }.map { it.message.text.take(200) }))
        }
    }

    /** The automation engine's own saved state, as written (it lives in the automation module, internal there). */
    private fun scheduledTasks(): JSONArray {
        val file = File(context!!.filesDir, "atom4_automation/state.json")
        val raw = runCatching { atom.core.io.AtRest.readText(file) }.getOrNull() ?: return JSONArray()
        val tasks = runCatching { JSONObject(raw).optJSONArray("tasks") }.getOrNull() ?: return JSONArray()
        return JSONArray().apply {
            for (i in 0 until tasks.length()) {
                val t = tasks.optJSONObject(i) ?: continue
                put(
                    JSONObject().apply {
                        put("id", t.opt("id"))
                        put("name", t.opt("name"))
                        put("prompt", t.opt("prompt"))
                        put("enabled", t.opt("enabled"))
                        put("schedule", t.opt("schedule")?.toString()?.take(300))
                    },
                )
            }
        }
    }

    /** "enabled", "disabled" or "default" (the manifest's state) for one of the app's components. */
    private fun componentState(cls: String): String {
        val ctx = context!!
        return when (ctx.packageManager.getComponentEnabledSetting(android.content.ComponentName(ctx, cls))) {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enabled"
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disabled"
            else -> "default"
        }
    }

    /** The newest entries of the searchable notification history (what notification_history reads). */
    private fun notificationHistory(): JSONArray = JSONArray().apply {
        val records: List<atom.context.notifications.NotificationRecord> = runCatching {
            atom.context.notifications.Notifications.history(context!!).search(null, null, null, 0, 10).first
        }.getOrDefault(emptyList())
        records.forEach { r ->
            put(JSONObject().put("package", r.packageName).put("title", r.title).put("text", r.text.take(200)).put("postedAt", r.postedAt))
        }
    }

    override fun getType(uri: Uri): String = "application/json"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val SHELL_UID = 2000
        const val ROOT_UID = 0
        const val PROVIDER_ID = "local-test-model"
        const val PROVIDER_NAME = "Local test model"
        const val LIGHT_MODEL_ID = "smart-light"
        const val LIGHT_MODEL_NAME = "Smart light"
        const val TEXT_CAP = 2_000
        const val ARGS_CAP = 400
        const val RESULT_CAP = 800
    }
}
