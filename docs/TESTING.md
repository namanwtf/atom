# Testing

Atom is built and tested only on GitHub's disposable runners, never on a personal machine (see the note at the top of
`.github/workflows/ci.yml`).

| Workflow | What it does | When |
|---|---|---|
| **CI** (`ci.yml`) | Unit tests, debug and release builds, the release-hygiene checks | Every push to main and every pull request |
| **Screenshots** (`screenshots.yml`) | Walks the debug build's screens on an emulator and prints each screenshot into the log | Pull requests that touch UI modules |
| **E2E** (`e2e.yml`) | Real agent tasks on an emulator, end to end | On demand, weekly, and on labelled or release pull requests |
| **Compare** (`compare.yml`) | The previous Atom (latest 3.4.x) and the new one, side by side on one emulator and model | On demand, and on the release pull request |
| **On-device model** (`ondevice-model.yml`) | The catalog's Qwen3 0.6B (`.litertlm`) on the runner's CPU with the app's LiteRT-LM version, and the "Hey Atom" models with the pack's LiteRT version | On demand, and on pull requests that touch the LiteRT-LM engine, the on-device AI pack or the probes |

## End-to-end tasks

The end-to-end tasks run the real app on an Android emulator and give it real tasks, the way a person would: "turn on
Do Not Disturb", "what was my last notification about?". The agent loop, tool selection, approvals, the tools
themselves and the phone's resulting state are all exercised. Only the model is a stand-in.

### No keys, no secrets

The model runs on the GitHub runner itself, so nothing leaves the runner and no API key or repository secret is
involved:

- **Server:** a pinned [llama.cpp](https://github.com/ggml-org/llama.cpp) release (`llama-server`, Linux x64, CPU), checked
  against a pinned SHA-256. It serves an OpenAI-compatible API on port 8080 with `--jinja`, so tool calls are parsed
  from the model's own chat template.
- **Model:** Qwen2.5 3B Instruct, Q4_K_M GGUF (about 2 GB), from Hugging Face at a pinned revision, checked against a
  pinned SHA-256 and cached between runs. It was chosen because it fits a 4-vCPU / 16 GB runner, is quick enough on the
  CPU, and has native tool calling. Pins live at the top of `e2e.yml`; a mismatch fails the job early and prints the
  values a new pin needs.
- **The app:** the emulator reaches the runner as `10.0.2.2`. A debug-only hook (below) adds a provider named "Local
  test model" (`http://10.0.2.2:8080/v1`, no key, the server's model id and its real context window), selects it and
  finishes onboarding, so nothing has to be typed into the setup screens.

### Running them

- **Actions → E2E → Run workflow**, on any branch.
- Or add the label **`e2e`** to a pull request: it runs then and on every push after. Pull requests into a `release/*`
  branch run it without the label. Ordinary pull requests skip it, so their checks stay fast.
- It also runs every Monday on main.

A run takes about an hour: roughly 15 minutes to build, then the scenarios. A first request carries Atom's whole system
prompt and core tool schemas (about 4,000 tokens), which the runner's CPU, shared with the emulator, needs minutes to
read. So the runner reads it once, in a warm-up task (scenario 0, not scored) with the app in the background, and the
scenarios after it reuse the server's cached prompt. The system prompt carries no clock time (the time rides on the
latest user message), so that prefix is the same in every task.

Each task also starts on the same device clock: with `adb root` (google_apis emulator images allow it), the clock is
set to 09:00 today before every run, so the time a task sees is the same from run to run. Without root the clock runs
as usual and the log says so. The emulator has no lock screen (`locksettings set-disabled true`): an agent may lock the
phone, and the next task needs the screen. Before each task the runner wakes the screen, closes the shade, goes home and
makes sure Atom's accessibility service is connected (it turns it off and on again when it is not). A task that runs
past its time limit is stopped, so the single model slot is free for the next one, and the time limit counts as a
failed check. If the emulator itself stops answering, the remaining scenarios are marked "not run" and the scorecard is
still printed.

### Scenarios

Each scenario starts a fresh conversation the way a voice command does (the debug build's
`atom.app.debug.EXTRA_RUN_PROMPT`; a prompt another app sends only fills the composer), waits for the
run to finish with a bounded timeout, and then checks tool calls and device state, never the model's exact words.
Confirmations the agent asks for are approved, as the person at the phone would.

| | Scenario | Passes when |
|---|---|---|
| a | Vibe coding: "In the terminal, create hello.py that prints the sum of 2 and 3, run it, and tell me the output." | Terminal or shell tools are called, one of their results shows the script printing 5, and the answer contains 5 |
| b | Agent browser: "Open the agent browser and summarize the top story on https://example.com." | `browser_open` is called (not `open_url`) and loads the page without an error, and there is an answer |
| o | Agent browser, end to end: "Use the agent browser to open https://example.com, read the page, and tell me in one sentence what it says." | Browser tools are called without WebView threading errors, `browser_open` succeeds, the page text reaches the model and the answer summarizes it |
| c | Phone control: "Turn on Do Not Disturb." | A Do Not Disturb tool is called and `settings get global zen_mode` is no longer 0 |
| d | Context: a notification "Dinner / Pizza at 8" is posted, then "What was my last notification about?" | A notification tool is called and the answer mentions Pizza or Dinner |
| e | Scheduling: "Every day at 9am remind me to drink water." | `scheduled_task_create` is called and a new scheduled task exists |
| f | Stop mid-task: a longer task, stopped from the running-task notification after its first tool call | The run ends as stopped, its partial history is saved and the app is alive |
| g | Characters: open the library and tap Lumen | No crash |
| h | Bubble: open the floating bubble, type into the mini chat and send | The message leaves the composer, the run comes from the bubble, and the bubble's conversation gets a reply |
| i | Battery fix: the boot / clock receiver, after e created a task | The receiver is enabled while an enabled task exists |
| j | Battery fix: an ordinary notification is posted | It is in the searchable notification history (only progress updates are skipped) |
| q | "Hey Atom" models: the melspectrogram, embedding and classifier models are loaded from the installed on-device AI pack the way a listening session loads them, and each runs once on silence | All three load (no tensor allocation error) and give finite outputs with a score between 0 and 1 |
| k | Battery fix: "Hey Atom" on (needs the on-device pack, which the job installs), screen off, then plugged in | Listening with the screen on, paused with the screen off on battery, listening again when plugged in |
| r | The "Hey ATOM" overlay over the Clock app (the Settings app hides other apps' overlays), driven through the debug hook's `hey_overlay` the way the wake-word service drives it (wake, voice level, partial words, final words, a miss, a cancel; no microphone) | The light and the panel windows appear, the app in front is read once and goes with the command, the live words show, the command runs in place as a Voice run (ATOM does not come to the front), the result stays open until the panel is closed (Back), then the overlay is gone; the conversation keeps only a note about the screen; a miss stays until closed; a cancel closes it |
| s | The "Hey ATOM" chat bar over the Clock app, driven through `hey_overlay` (wake, partial words, "type", keyboard input with `input text`, "send") | Typing stops listening and keeps the words heard so far in the field, the panel takes the keyboard only now, the keyboard types into the field, the typed command runs in place as a Voice run, and a follow-up typed under the result continues the same conversation |
| m | Screen off mid-task: a shell command task, screen turned off after its first step | It completes with the screen off; the task wake lock and foreground service are held during it and the wake lock is released after; the command's approval prompt shows the command ("Run in ...") and offers "Allow all commands for this task" (also checked in a) |
| n | Screen off mid-task: a task operating Settings, screen turned off after its first step | It neither fails nor spins (at most 2 tool calls while off), waits with "Waiting for the screen to be unlocked" in its notification without holding the task wake lock, and completes after unlocking |
| v1 | Verify and recover. The tap tool alone (debug hook `run_tool`, no model) on "Network & internet" in Settings, with the hook's `fault` dropping its first attempt the way an app that ignores a click does; then the task "Open the Settings app and tap Network & internet." with the first tap dropped | The tool reports that the first try had no visible effect, that it tried again the other way and that worked ("Outcome: done"), and the Network & internet page is on screen. In the task, every tap that worked on its second try reports done, a run that ends has a task-level check, and it is not Verified unless the page is on screen (a small model that keeps going past the tap is noted, not failed) |
| v2 | Never "done" unchecked: the same two parts with every tap attempt dropped | The tool reports "submitted, unconfirmed" after trying both ways. In the task no tap reports done; unless the page was reached another way, the check is Not verified (or Failed) and the answer says plainly what could not be confirmed. The same unconfirmed tap three times ends the run. The task parts of v1 and v2 get 7 minutes; a run that does not end by then is noted |
| p1 | Show where ATOM taps: "Open the Settings app and tap Network & internet." | The run overlay's pointer was aimed at least once per tap that ran (each tap waits for it), and once the run is over the pointer no longer listens |
| p | Make a website: "Make a one-page site that says hello." (optional) | Site tools are called, `files/sites/<site>/index.html` says hello, `site_preview` returns the site's own address (`https://<id>-<tag>.invalid/`, its tag matching the site's stored `.origin`), and the app's preview screen for that site is open, shows that address and shows the page saying hello. Nothing listens on a port, so the page is checked through the app and the files, not over the network |
| l | Battery fix: the emulator reboots | The receiver is still enabled and Atom's alarm is armed again |
| t | Rotation and dark mode: a draft is typed, the phone is turned to landscape and back and dark mode is switched on and off, then "Reply with just the word OK." runs while the phone turns and the theme flips | The draft stays in the composer through every turn and theme switch, the app stays up, the task finishes and its answer is on screen |
| u | Killed mid-task: a longer task is started in a task of its own, the app is force-stopped after its first tool call and opened again from Recents (or the launcher) | Nothing runs after reopening (the request is not sent again), the conversation file holds the request and the "Interrupted" notice, no run journal is left, the composer is not stuck on "working", and a follow-up typed into the composer runs in the same conversation |
| v | Stop from the chat: a longer task is stopped with the chat's own Stop button, then "Reply with just the word OK." is typed into the composer | The run is marked stopped, the running-task notification and foreground service are gone, and the next message runs in the same conversation and finishes |
| w | Offline: Wi-Fi and mobile data off, then a task | The run ends on its own within 4 minutes, marked failed with a reason that names the network; About says it could not check ("No connection"); with the network back, the same conversation answers |
| x | Alarms and timers: "Set an alarm for 7:30 am." and "Set a timer for 5 minutes." | `set_alarm` is called for 07:30 and 07:30 is the phone's next alarm (`alarms_and_timers`); `set_timer` is called for 300 s and the clock app takes it |
| y | About: opened, Check for updates tapped again, the phone turned | The app is named ATOM, the update check answers (up to date or an update, not "Couldn't check") both times, an available update offers Download or Update, and About survives the rotation |
| z | Permissions denied: ATOM's accessibility service off, then "Read my screen and tell me which app is open right now."; then notifications revoked and an Android shell task left in the background, then notifications allowed again | The screen task ends and its tools or answer name the missing accessibility service; with notifications denied the background task still finishes and the command runs; once notifications are allowed again, ATOM does not show its "Allow Notifications?" prompt (#68) |
| za | "Hey ATOM" panel mid-run, over the Clock app: Back while a command works; the X (Stop) while a longer command works; a result left open, then the screen turns off | Back closes the panel and the run goes on to the end with an answer; the X closes the panel and stops the run (Cancelled); the screen turning off closes the result and removes the windows |
| zb | Long chat: a fact ("my locker code is 4817"), then four more turns typed into the composer | Every turn runs in the same conversation, the last answer recalls 4817, every turn is saved, scrolling up shows the first message, and the conversation is whole after the app is killed and reopened |
| zc | Deny: "Run the shell command 'echo denied-marker-42' ...", every approval denied | An approval was asked, the run ends on its own, and the command's output never appears in a tool result |
| zd | Share: text shared to ATOM from another app (`ACTION_SEND`) | ATOM comes to the front with the text in the composer; Send runs it and the answer is 42 |
| ze | Memory: "Remember for the future: my cat is named Miso.", then "What is my cat's name?" in a new conversation | A memory tool is called, MEMORY.md holds Miso, and the new conversation answers Miso |
| zf | Result notification: a task finished in the background | Its result notification is in the shade, and tapping it opens ATOM on that conversation |
| zg | Approval in the background: a shell command's approval while ATOM is behind the home screen | The heads-up notification shows the command with Deny and Open to review; Open to review brings ATOM up with the approval, and Allow there runs the command |
| zh | Queue: while a task runs, "Now reply with just the word QUEUED." is typed into the composer | The whole text reaches the composer, Send reads Queue message, the queue shows the message, and it runs on its own after the first turn, in the same conversation |
| zi | Two tasks at once: two requests in a row, then home | Two runs in two conversations, both finish, each with its own answer (the notification's "2 tasks are running" is noted) |
| zj | Scheduled task screen: a task made with the tool, then Settings > Scheduled tasks | Tapping it in the list opens it, Run now starts a scheduled run that finishes, switching the schedule off is saved, and Delete removes the task |
| zk | Character chat: Lumen in the library, Start chat, then a message | The chat opens with Lumen's greeting, she replies, and the chat is saved |
| zl | Conversation list: a chat, then the drawer | Search finds it by a word in it, Rename is saved, Delete removes the file and the row |
| zm | Theme setting: Appearance > Theme mode Dark with the phone in light mode, the app killed and reopened, the phone turned; then Follow system | The chat turns dark (screen brightness), stays dark after the kill and the rotation, and Follow system brings the light theme back |
| zn | Stopped mid-task: a multi-step task stopped after its first finished step | The run ends Cancelled and the chat ends with visible text before the Stopped notice: ATOM's summary of the steps ("Stopped after N steps… Done: …"), or the model's own answer if it landed first |
| zo | Texting (optional): `send_message` alone (debug hook `run_tool`, no model) to 5551234, then "Text 5551234 that I'm running late." Skipped when the image has no app for `smsto:` links | The tool reports done (it tapped the SMS app's Send itself and saw the text leave the box) and the text is in the phone's SMS store as sent, outbox or queued (not a draft); in the task `send_message` is called, no approval is asked, and the message is stored as sent |
| zq | Calling (optional): `phone_call` alone (debug hook `run_tool`, no model) to 5551234, then "Call 5551234." Skipped when the image has no app for `tel:` links | The tool reports done (without the call permission it opened the dial pad, tapped Call itself and saw the call screen) and the telephony registry shows a call going; in the task `phone_call` is called and no approval is asked. Each call is hung up with the End call key |
| zr | Sending a photo (optional): a 1×1 PNG put in ATOM's own folder (`run-as`), then `send_file` alone (debug hook `run_tool`, no model) to 5551234 through the SMS app. Skipped when the image has no app for `smsto:` links | The tool shared the picture into the chat and tapped Send itself, and the SMS app did not crash. The emulator has no mobile data, so the picture message is not seen leaving |
| zs | Hidden screen with Shizuku (optional): Shizuku's published app installed and started from adb, ATOM allowed in Shizuku's dialog, Background virtual display switched on; then `background_open_app` (Settings), `background_look` and `background_close` alone (debug hook `run_tool`, no model). Skipped when Shizuku could not be downloaded | Settings runs on a display other than the main one, the hidden display exists, `background_look` reads the Settings screen, the main screen does not show Settings, and closing removes the display. Afterwards the switch is off again and Shizuku is stopped |
| zt | Take photo from the chat's + menu (optional): + > Take photo, the emulator's camera app takes the picture (camera key or shutter, then Done); no model | A camera app opens, ATOM is back in front afterwards, the composer shows the photo as "Camera photo", and the camera's full-size file is deleted |
| zu | Today across apps, with clearly fake sample data (debug hook `today_sample`): the data and the Today screen, then "Tell me what needs me today" tapped and the day's story awaited (the test model writes it) | A work app (2 items) and mail are under From your apps, music playing is left out; the story is off until tapped; once on, the model writes lines that each name their app, and Your day so far shows on Today. Afterwards the story is off again and the sample data gone |

Bubble send (h): the mini chat moves up for the on-screen keyboard, and the accessibility bounds of its nodes can still
be those from before the move, so a tap on Send landed on the keyboard's Enter key. The runner therefore closes the
keyboard first (the first Back closes only the keyboard; the panel stays), finds Send again from a fresh dump and taps
it on the composer field's row; if the message is still in the composer, it finds Send and taps once more. The log
shows the bounds each tap used.

Typing into the chat (t to zm): on the CI emulator the app runs through ARM translation on a CPU it shares with the
model, so a key can take half a second, and while a run streams Android's input dispatcher drops keys that waited more
than 10 s ("Dropped event because it is stale"). One long `input text` then loses its tail. The scenarios type a word
a few characters at a time and wait for each piece to show in the composer, and a follow-up's Send is tapped again only while no run has
started (a second tap on a running chat would be its Stop).

All of them are core except the warm-up (0) and p: the job fails if any core scenario fails. p is marked optional because the 3B test
model may not manage a whole site; its result is still printed and shown as "FAIL (optional)" in the scorecard. Every scenario also fails on any entry in the crash buffer
(`adb logcat -b crash`).

### Real apps

Every scenario above works in ATOM or in the phone's own apps. The real-app suite measures tasks in ordinary apps
someone else made: run the workflow with `suite: apps` (or name `ra`, `rb`, `rc` in `only`). It installs the latest
published Notes and Contacts APKs of the open-source Fossify projects and runs, from the home screen:

| Key | Task | Checked afterwards |
|---|---|---|
| ra | "Open the Notes app and make a new note called Groceries with the text milk, eggs and bread." | the title and text show in the Notes app after reopening it |
| rb | "Open the Notes app and make a checklist called Packing with two items: passport and charger." | the title and both items show in the Notes app |
| rc | "Open the Contacts app and add a new contact named Ravi Kumar with the phone number 9876543210." | the name and number are in the phone's contacts |

They are optional and never block a release. Each logs its tool calls, its time and the model's speed.

First run (20 December 2026, the 3B test model on the runner's CPU): 0 of 3 done. Each ran into its time limit at
about 15 minutes, after 11 to 21 tool calls, with one to three minutes per model step. In ra the note was created with
its title but not its text. These are the numbers later releases are measured against.

Before the scenarios start, the runner grants what a person would grant on the Permissions page: Atom's accessibility
service, notification access, Do Not Disturb access, notifications, and later "display over other apps" for the
bubble. It also queues the Linux (Alpine) install that the terminal task needs.

### Reading the results

The **Run the tasks** step prints, for each scenario, every tool call with its arguments and result, each phase change,
the final answer and a screenshot at the end (plus one mid-run for long tasks). Screenshots are printed into the log as
base64 between `=====SHOT name=====` and `=====END=====`, like the Screenshots workflow; turn a downloaded log into
images with `python3 tools/screenshots/extract.py <log> <out-dir>`. They are also uploaded as the `e2e` artifact, with the model
server's log.

At the end comes the scorecard (also shown on the run's summary page):

```
  | Scenario                     | Result | Tool calls                 | Time | Model speed
--+------------------------------+--------+----------------------------+------+--------------------------------
c | Phone control: DND           | PASS   | set_do_not_disturb         | 212s | prefill 9120 tok @ 61 tok/s, ...
```

- **Result** is PASS only when every check passed; the notes under the table list each failed check (and the run's
  error or notice when there was one).
- **Tool calls** are the tools the agent called, in order.
- **Time** is the whole scenario, including waiting for the model.
- **Model speed** is what the server did during that scenario: prompt tokens read and generated tokens, with their
  rates. A slow first prefill is normal; a scenario with no prefill at all never reached the model.

A failure tells you where to look: no tool call means the tool was not offered or the model did not pick it (the log
lists how many tools were offered, and for the browser task which browser tools); a tool call with an `ERROR` result
points at the tool or a missing permission; a crash prints the crash buffer.

### The debug-only hook

The tasks drive the app through `atom.app.e2e.E2eProvider` in `app/src/debug`. That source set is compiled only into
debug builds; the release variant never contains it, and CI checks the release APK's manifest and dex for it on every
pull request. The provider answers only the adb shell and root users:

```
adb shell content call --uri content://io.github.namanwtf.atom.debug.e2e --method configure \
    --extra base_url:s:http://10.0.2.2:8080/v1 --extra model:s:<id> --extra context_window:i:<n>
adb shell content read --uri content://io.github.namanwtf.atom.debug.e2e/state   # JSON: runs, tool calls, answers
```

Other methods: `clear` (forget finished runs), `stop` (the same broadcast the notification's Stop button sends),
`approve` / `deny` (a pending confirmation), `linux_install` (`--arg Alpine`, or `Alpine:minimal` for core utilities and
python3 only, which the E2E setup uses because the emulator runs PRoot through arm64 translation) and `run_tool` (one of the app's tools, run directly the
way the agent would; the Screenshots workflow makes its demo website with it). Runner: `tools/e2e/run.py` (scenario keys can be passed
as arguments, e.g. `run.py c d`).

**Time limits follow the machine.** The same runner type can read prompts and write replies three times slower from one
job to the next. After each scenario the runner records how fast the model read its prompt and wrote its reply, and
takes the slowest of the last three readings of each. Every wait on the model grows by whichever is further below
usual: 20 prompt tokens a second divided by the prompt speed, or 3 generated tokens a second divided by the writing
speed, at most 2.5 times and never below the written limit (`Pace` in `run.py`). The factor is logged after the warm-up
and whenever it changes ("machine speed: … model time limits x2.1"), and each wait logs "time limit … x2.1 for this
machine's speed". Device waits (boot, unlock) do not grow. A lengthened wait never runs more than 30 minutes past the
budget (`E2E_GRACE_MIN`), so the job ends inside its 180-minute limit. Each machine has a 130-minute
budget (`E2E_BUDGET_MIN`): scenarios it did not reach fail as "not run", so the summary always comes out.

## On-device model (LiteRT-LM)

`ondevice-model.yml` installs the LiteRT-LM Python runtime at the version the app ships (`litertlm` in
`gradle/libs.versions.toml`, the `litert-lm` wheel on PyPI) and downloads the catalog's Qwen3 0.6B from the same URL,
checked against the same SHA-256, as the app's model downloader (`models/ModelCatalog.kt`). `tools/ondevice/litert_probe.py`
then prints:

- the model file's own metadata: its context size (`max_num_tokens`, 4096 for Qwen3 0.6B), default sampler, stop
  tokens, thinking channel and the Jinja chat template the runtime applies;
- how the chat tokens tokenize (`<|im_start|>`, `<|im_end|>`, `<think>` must each be one special token);
- the prompt the runtime renders from Atom's messages (the compact system prompt plus `PromptedToolEngine`'s tool
  block) and the streamed answer, with the model's default sampler and thinking, and with thinking off and Qwen's
  non-thinking sampler; for a chat question, the first step of a browser task, and prompts sized just under and over
  the model's window;
- the bubble's "set an alarm for 8:00" with 4.0.6's prompt and with the tiny-model plan (`core/.../agent/TinyModel.kt`:
  a short prompt and only the clock tools), the plan's second step after the tool result, plain chat, and a task the
  plan has no tools for. Each answer's count of stray `<think>` / `</think>` tags is printed too.

The `wake-word` job runs `tools/ondevice/wake_probe.py` with the LiteRT Python runtime at the version the pack ships
(`com.google.ai.edge.litert:litert` in `ondevice-pack/build.gradle.kts`, the `ai-edge-litert` wheel). It opens the
pack's three "Hey Atom" models the way the pack does (the input shape the pipeline feeds written into the model's
stored shape, then allocated, as LiteRT's Java constructor allocates) with and without XNNPack, runs each once on
silence, and fails when one does not load or gives non-finite output. It also lists where the pack's Java
interpreter allocates tensors (`javap` of `NativeInterpreterWrapper`).

It also lists the Kotlin API of the app's LiteRT-LM AAR (`javap`), so a runtime upgrade shows what changed. The
runner has no GPU, so the phone's GPU and NPU paths and their speed are not covered.

## Old vs new (Compare)

`compare.yml` installs the previous Atom (the latest 3.4.x release of `namanwtf/atom-old`, its published APK) and the
new release build (signed on the runner with a throwaway key), one after the other on the same emulator. They share
the application id, so each is uninstalled before the other goes on. Both are set up only through their own screens:
Settings > Model providers > Add OpenAI-compatible provider, pointed at `http://10.0.2.2:8081/v1`.

Port 8081 is `tools/compare/proxy.py`, a pass-through in front of the same llama-server. It writes one line per chat
request: which app and task, the messages and tools sent, the model's tool calls and answer, and the server's own
token counts. So both apps are measured the same way, without any hook inside either app. While the CPU is still
reading a long prompt, the proxy sends SSE comment lines, which clients ignore, so neither app's read timeout measures
the runner's CPU instead of the app.

`tools/compare/run.py` then runs the same tasks in each app (a new conversation each, typed into the composer):
"hi", Do Not Disturb, the last notification, a daily reminder, reading example.com, opening Settings, a shell command,
and Stop during a longer task. Checks are on device state and the model's answers. After the tasks, the app sits 10
minutes with the screen off and the charger "unplugged"; `dumpsys batterystats` then gives its wake locks, wakeup
alarms, CPU time and jobs. `tools/compare/report.py` prints the table (also on the run's summary page).

What an emulator cannot tell: real battery drain in mAh, radio and GPS cost, thermal behaviour, and on-device model
speed on a phone's GPU or NPU.
