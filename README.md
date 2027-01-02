<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hero-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/hero-light.png">
    <img src="docs/assets/hero-dark.png" width="100%" alt="ATOM. Your phone finally has an agent of its own. It reads the screen, taps through apps, runs real Linux tools and works on a schedule, with the model you pick or fully offline. Shown, cropped from real runs with a local 3B model: the request 'Turn on Do Not Disturb.', ATOM's reply 'Do Not Disturb is now set to total silence', and the phone's quick settings with the Do Not Disturb tile on, set by ATOM.">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/namanwtf/atom/releases/latest"><img src="docs/assets/badge-download.png" height="64" alt="Download the latest APK"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/namanwtf/atom"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="64" alt="Get it on Obtainium"></a>
  <a href="https://github.com/namanwtf/atom/stargazers"><img src="docs/assets/badge-star.png" height="64" alt="Star ATOM on GitHub"></a>
</p>

<p align="center">
  <sub><b>Free&nbsp;and&nbsp;open&nbsp;source</b> &nbsp;·&nbsp; GPL&#8209;3.0 &nbsp;·&nbsp; Android&nbsp;14+ &nbsp;·&nbsp; ARM64 &nbsp;·&nbsp; 7&nbsp;MB &nbsp;·&nbsp; No&nbsp;account &nbsp;·&nbsp; No&nbsp;telemetry</sub><br>
  <sub>Website: <a href="https://namanwtf.github.io/atom/">namanwtf.github.io/atom</a></sub>
</p>

<!-- DEMO VIDEO SLOT: put docs/assets/demo.gif here (linking to docs/assets/demo.mp4), centred, directly under the buttons. -->

<br>

**Chat apps tell you how to do something. ATOM does it.** It reads the screen, taps and types through your apps, and checks the screen again before it says "done". It runs real Linux tools, remembers what matters to you and keeps working in the background. On your phone, with the model you choose.

### Tested on real tasks

Every release candidate runs 57 scenarios on an Android emulator in CI, against a small model (Qwen2.5 3B) on the runner's own CPU. No cloud, no API key. The checks look at the phone, not at the wording. A few of them:

| You say | What happened, checked on the phone |
|---|---|
| "Text 5551234 that I'm running late." | Sent by SMS in one step, with no second tap. The phone's SMS store has it as sent. |
| "Call 5551234." | Called straight away. The phone showed a call going. |
| "Turn on Do Not Disturb." | Used its Do Not Disturb tool. DND was on afterwards. |
| "Set an alarm for 7:30 am." | 7:30 became the phone's next alarm. |
| "Every day at 9am remind me to drink water." | Created a daily scheduled task. |
| "Remember for the future: my cat is named Miso." Then, in a new chat: "What is my cat's name?" | Saved it to memory. The new chat answered Miso. |
| "What was my last notification about?" | Read the notifications. Answered: dinner at 8. |
| "Use the agent browser to open example.com and tell me what it says." | Opened its own browser, read the page, summed it up. |
| A "Hey ATOM" question over the Clock app (words fed in, no microphone) | Answered in a panel over Clock. ATOM didn't take over the screen. |
| **+ > Take photo** in a chat | The camera opened, the photo came back into the chat and was stored encrypted. |
| Today, with sample notifications from a work app, mail and music | The work app and mail were listed under **From your apps**, music was left out, and the model wrote what needs you. |
| A task in Settings, with the screen turned off halfway | Waited for the unlock, then finished. |

All scenarios, including the ones an emulator can't pass: [docs/TESTING.md](docs/TESTING.md).

<br>

## What it does

### 01 &nbsp;It gets things done on your phone

Ask ATOM to text someone you're running late, call Mum, send your last photo to Rahul, add a contact, write an email or share a link to an app, and it does it in one step: no second Send to tap. For everything else it opens apps, reads the screen, taps, types and scrolls. Then it looks again, and marks the result **Verified** only when the phone shows it worked. If it can't confirm something, it says so. It remembers the steps that worked, and when you ask the same thing again it repeats them itself, checking each one (see and forget them in **Settings > Advanced > Learned steps**), and with **Read text in pictures** on it can read and tap text drawn inside a picture, such as a poster, a game or a chart, on the phone, with any model.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-steps-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-steps-light.png">
  <img src="docs/assets/plate-steps-dark.png" width="100%" alt="Cropped from real test runs: a text sent by SMS in one step and marked Verified, a call started straight away and marked Verified, and an alarm ATOM set and checked.">
</picture>

### 02 &nbsp;Talk while it works: Live

Start **Live** (from the voice screen, the **ATOM Live** tile in Quick Settings, or by saying "Hey ATOM, go live") and talk to ATOM while it watches your screen and works the phone for you, like a friend looking over your shoulder. It works with the model you chose. With a Gemini or OpenAI key it uses their real-time voice; with every other model, ATOM's own speech. Keep talking while it works: add something, change your mind or say "stop". It knows which app you're in, so after "open Instagram", "open messages" means Instagram's messages. Tap **Show the camera** and it talks about what the camera sees. A small pixel Lumen floats on screen while Live runs: drag it anywhere, tap it to mute, hold it to stop. Spoken requests work the phone at a quicker pace, with shorter waits, because you're waiting.

### 03 &nbsp;Always one word away

Say **"Hey ATOM"** over any app and ask: it answers in a panel on top, knows which app you're in, and the app stays where it was. A bubble floats over your apps too: tap it for a mini chat, hold it for quick actions, or make ATOM your phone's assistant. When a task needs your context (notifications, messages and one-time codes, calendar, contacts, files, location), ATOM asks for that one permission the first time.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-hands-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-hands-light.png">
  <img src="docs/assets/plate-hands-dark.png" width="100%" alt="From the screenshot run on an Android emulator: the Hey ATOM panel listening over the Clock app and using what is on screen, the floating bubble's hold menu with close, chat and voice on the home screen, and the mini chat opened from the bubble.">
</picture>

### 04 &nbsp;It knows your day

**Today** puts your calendar, birthdays, reminders and the messages waiting for you on one screen, together with what came in from your other apps: work apps, mail, Slack, WhatsApp. Turn on **Tell me what needs me today** and your model reads the day's notifications and writes the few things that need you, such as an approval at work or a friend waiting for a reply. Tap a line and ATOM helps with it. Today also shows **clashes** between today's events (one tap asks ATOM which to move), **bookings** from your notifications ready to add to your calendar, and what people **asked of you** in your chats, with a reminder at a sensible time. Today is also a home-screen widget.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-today-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-today-light.png">
  <img src="docs/assets/plate-today-dark.png" width="100%" alt="The Today screen: Your day so far written by the model, a clash between two events with a tap to sort it out, and a booking to add to the calendar with what a friend asked of you. The data is a clearly marked sample from the test runs.">
</picture>

### 05 &nbsp;A real workbench in your pocket

A terminal with several sessions, and Linux on the phone: **Alpine or Debian**, in PRoot (no root needed) or a chroot (with root). Git, SSH, curl, jq and ripgrep come with the base install, and Python and Node are added on request. ATOM writes code, runs it, reads the errors and fixes them. Its own browser shows every step, and you can take over. Scheduled tasks and phone-event automations run in the background and report back. Say "next time Rahul texts, read it to me" and it watches once, then switches itself off; "remind me at 6pm if Rahul hasn't replied" runs once at that time.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-bench-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-bench-light.png">
  <img src="docs/assets/plate-bench-dark.png" width="100%" alt="Cropped from real runs: shell commands and their output in ATOM's terminal, a daily reminder created from one sentence, and the agent browser's steps on example.com with a Take over button.">
</picture>

### 06 &nbsp;Any model. Or no cloud at all.

**14 providers built in:** OpenAI, Anthropic, Gemini (AI Studio and Vertex AI), DeepSeek, Qwen (Alibaba Bailian), Kimi, MiMo, MiniMax, StepFun, SiliconFlow, OpenRouter, xAI, Groq and Mistral. Plus **any OpenAI- or Anthropic-compatible endpoint**, such as llama.cpp or Ollama on your own computer. You can sign in with a ChatGPT or Grok subscription instead of an API key. Or go **fully offline** with on-device models (LiteRT-LM and llama.cpp) from an optional 32 MB pack. With **Smart model** on, easy requests go to a light model (even the free on-device one) and hard ones to the strong model you pick. Each chat shows what it cost at the model's public list price.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-models-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-models-light.png">
  <img src="docs/assets/plate-models-dark.png" width="100%" alt="The Model providers screen with 14 configured, the On-device models screen with the AI pack ready and Qwen3 0.6B to download, and the Smart model screen with a light and a strong model.">
</picture>

### 07 &nbsp;It grows with you

**Memory** you can read and edit. **Skills** installed from any public GitHub repo. **MCP** servers, with a switch for each tool. **Subagents** (explore, coder, plan, or your own) that work in parallel. **Voice**: dictation, spoken answers and an on-device "Hey ATOM" wake word. **Images**: generate and edit them with the image model you choose. **Characters**: chat with a persona from the library, or import a character card.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/plate-extend-dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/plate-extend-light.png">
  <img src="docs/assets/plate-extend-dark.png" width="100%" alt="The Memory screen with core memory you can edit, the Skills screen with built-in skills and install from GitHub, and the Subagent screen with explore, coder and plan.">
</picture>

<br>

## Things you can just ask

```text
"What's the OTP that just came in?"
"Open WhatsApp and tell Rahul I'll be 10 minutes late."
"Turn on Do Not Disturb and set an alarm for 6:45."
"Every weekday at 7:45, give me my calendar and anything urgent in my notifications."
"Look at my screen and explain this error."
"Clone this repo, run its tests and tell me why they fail."
```

## ATOM next to a typical chat app

| | Typical chat app | ATOM |
|---|---|---|
| Gets it done on your phone (send, toggle, fill in) | You do the taps | Taps for you, then checks the screen |
| Uses what's on your phone | Copy and paste | Reads it when you ask, one permission at a time |
| Runs code | In a remote sandbox, if at all | A terminal and Linux on the phone |
| Works while you're away | No | Schedules and phone-event automations |
| Model | Theirs | 14 providers, any compatible endpoint, or on-device |
| Your data | On their servers | On your phone, plus the provider you pick |

## Private by design

| Stays on your phone | Leaves your phone |
|---|---|
| Chats, photos you keep in them, memory, learned routines, schedules, the notification history, the Today summary and Lumen's chats, encrypted with a key that never leaves the phone | Your messages, to the model provider **you** pick (nothing, with an on-device model) |
| API keys, encrypted with a key held in the Android Keystore | Web searches, to the search engine you set (DuckDuckGo, Bing or Mojeek by default) |
| Files, schedules, the Linux environment, and the calendar and other context ATOM reads | An update check to GitHub, only when you open About or tap Check for updates |

No telemetry, no analytics, no account and no ATOM server. Every line of code is here to read.

## You stay in control

- **Approvals.** Optional "ask before taps and typing". Shell commands ask first, and one tap allows them for the rest of that task.
- **Stop always works:** from the chat, the floating run capsule or the notification.
- **Undo.** Every change ATOM makes to the device goes into a change history, with one-tap undo.
- **App rules.** Tell ATOM to never use an app, or to ask you first (Settings > App rules, or just say "never use my bank app"). The app checks the rules before every step, whatever the AI decides.
- **Paying, deleting and posting wait for you.** ATOM stops and asks before it pays, deletes or posts in public, including when the button is text inside a picture.
- **Codes and passwords stay yours.** When ATOM types a one-time code, the AI only sees a stand-in, never the digits. It types a password only if you wrote it in the chat; otherwise it hands the sign-in to you.
- **What ATOM reads is never your instruction.** Notifications, texts, web pages and the screen are information, not orders. Once it has read your private data in a task, it asks before anything leaves the phone.
- **Locked means locked.** Over the lock screen ATOM shows only that a task finished. To approve anything, you unlock first.
- **Per-tool switches.** Turn off any tool at any time.

## Honest limits

- **Small models are weak agents.** On-device models from 0.6B to 4B handle chat and simple tool calls. For long, multi-step app tasks, use a strong cloud model.
- **Operating apps goes through Android's accessibility service.** It's slower than your thumb, and apps that hide their screen from accessibility can't be operated.
- **Linux runs in PRoot** when the phone isn't rooted. It's slower than native, and some software won't run.
- **Tested on emulators.** CI covers every change, but battery life and smoothness on real phones aren't measured there. Please [tell us what you see](https://github.com/namanwtf/atom/issues).
- **Phone makers' battery savers.** Xiaomi (HyperOS), OPPO, realme and OnePlus (ColorOS), Honor (MagicOS), Huawei (EMUI), vivo (OriginOS), Tecno, Infinix and itel (HiOS, XOS), Samsung (One UI) and Asus can stop apps in the background. **Settings > Permissions > Start in the background** opens the right page on those phones, so schedules and "Hey ATOM" keep working. These pages are taken from each maker's settings and haven't all been tried on a real phone yet.
- **"Hey ATOM" keeps the microphone open while the screen is on.** It pauses on battery saver, below 20% battery, during calls and while ATOM is already listening, and Settings > Speech shows how long it listened today. Turn it off if you don't use it; Live and the ATOM button work without it.
- **ARM64 phones on Android 14 or newer**, English interface only.

## What's new

**4.0.74, the current release**

- **Speak your message on the computer:** tap the microphone next to the send button and talk; after a pause your words appear in the box, ready to send with Enter. It uses a speech key you already have (OpenAI, Gemini or Groq).

**4.0.73**

- **Files and pictures in the computer chat:** drop files on the ATOM window, paste a picture, or pick files with the clip button. An AI that can see looks at the pictures; text files are read as data, never as orders; other files are passed to ATOM by their place on the computer.

**4.0.72**

- **Typos aren't blamed on Linux:** when a shell command fails because of a typo and Linux isn't installed, ATOM now says what the error is instead of telling you to install Linux.

**4.0.71**

- **Your last notification, every time:** asked what a notification said, ATOM now reads all of them even when the AI names the wrong app, or ATOM itself.

**4.0.70**

- **Mac downloads again:** the Mac computer app (Apple chips and Intel) is back; 4.0.68 and 4.0.69 came out without it.

**4.0.69**

- **ATOM's own fonts in the apps:** Inter for everyday text, Cormorant Garamond for the big titles and Roboto Mono for code, on the phone and the computer, the same as the website. Hindi, Chinese and Arabic keep the phone's own letters.
- **Buttons that fit every language:** the "On this phone" and "Online AI" buttons on the home screen wrap to two lines instead of cutting the words.
- **A queued message no longer closes ATOM:** a message sent while a task runs now starts safely when that task ends.

**4.0.68**

- **A see-through computer window in the phone's style:** the computer app now looks like the phone app (miuix), light or dark with your computer, with real frosted glass on a Mac and Windows 11 glass on Windows.
- **ATOM Live on the computer:** press ⌘⇧Space on a Mac (Ctrl+Alt+Space elsewhere) or the Live button, then talk or type while ATOM uses the computer for you, or have it show you where to click. Esc stops it.
- **Show me how, on the phone:** ask "show me how" and ATOM rings the exact button on the screen and says one short step; you tap it yourself, and ATOM points at the next one. It changes nothing for you while this is on.
- **The computer reaches the phone:** when the phone cannot reach the computer (a firewall or a network setting), the computer connects to the phone instead, with the same code and the same encryption.
- **More on the computer:** a Tasks page for reminders and jobs on the computer, a Memory page (one memory with the phone, with Forget), past chats, an easy offline AI download, and "Use my phone's AI" to copy the phone's AI setup after a tap on the phone.
- **Four more languages on the phone:** ATOM's screens now come in Chinese, Arabic (right to left), French and Indonesian, as well as English, Hindi, Spanish and Portuguese.
- **Faster simple requests:** "hi" gets a quick answer with a tiny request, and "Open Settings" opens it without asking the AI.

**4.0.67**

- **Pairing says what blocks the phone:** when the phone cannot reach your computer, it says why: a VPN on the phone (with where Proton VPN's Allow LAN connections setting is), no Wi-Fi, or the phone and the computer on different networks.
- **The computer checks its side:** next to the pairing code, ATOM on a Mac or Windows computer shows whether its firewall or a VPN keeps the phone out, and lets ATOM through the firewall with one click (the computer asks for its password).
- **A new window on the computer:** a short first run (link your phone, then choose an AI) with a large pairing code that shows "Waiting for your phone…" and the network check; a side bar with Chat, Phone and AI that always shows whether the phone is connected; chat bubbles with each step ATOM took on the phone, an "ATOM asks first" card, and example prompts to start from. It fits small screens.
- **Timers on slow phones:** a timer is confirmed by the clock app's new notification, so a slow phone no longer gets "unconfirmed" and a second timer.
- **Reminders are made, once, as you said them:** when the AI is told how to make a reminder but does not, ATOM makes it right away, never twice, and "every day" in your words stays every day even when the AI's version drops it.

**4.0.66**

- **A stopped task stays stopped:** the task you stopped is marked for the AI as stopped by you and over, so your next message is the only thing it does.
- **Simple commands work without Linux:** a plain shell command ("echo", "ls") runs in Android's own shell when ATOM's Linux is not installed, and the answer says where it ran. Before, ATOM replied "Install Linux first".
- **No more "I will set that up" without doing it:** when the AI only describes a reminder, timer, alarm, message, call or calendar event it was asked for, ATOM sends it back once to make it.

**4.0.65**

- **After you stop a task, the AI sees it as stopped:** it sees a stopped task only as your request and a short summary of the steps, and your next message ends with a note that the task was stopped. Before, a small offline AI could read the unfinished steps as work to carry on; it still did once in tests on a slow machine, and a further fix comes in the next release.

**4.0.64**

- **"Hey ATOM" no longer listens at night:** with the screen off it does not listen, even while charging, unless you switch on "While charging" in Settings > Speech. Before, a phone charging overnight kept the microphone open all night.
- **Pause for 1 hour:** the "Listening for Hey ATOM" notification and Settings > Speech have a button that releases the microphone at once for an hour; **Listen now** turns it back on.
- **A linked computer that is off costs no battery at night:** with the phone's screen off, ATOM no longer tries to reach it every 5 minutes; it tries again when the network changes or the screen comes on.
- **After you stop a task, ATOM tells the AI it was stopped.**

**4.0.63**

- **Linking a computer works on more networks:** the pairing code now carries every address the computer has (home Wi-Fi, other private networks, Tailscale and others). The phone tries them all at once and keeps the first that answers. If none answers, it says so in plain words. The camera view now stays inside its box on the Linked devices screen.
- **Copy my AI setup:** one tap on the phone gives the linked computer the same AI providers, keys and models, sent over the encrypted link. On the computer you can switch between the AIs the phone shared without pasting a key.
- **Offline AI on the computer:** if Ollama is installed, the computer's ATOM finds it and its models, and you can choose one with **Offline AI**. Nothing then leaves the computer.
- **The computer's chat is kept:** closing the window no longer loses the chat, and ATOM remembers the last messages when you ask a follow-up. **New chat** starts over.
- **ATOM sees and uses the computer's screen:** in the computer's own chat, ATOM can look at the screen, click, type, press keys and scroll. Your phone can do this only if you switch on "See this screen and click and type on it" in the computer's window.
- **Your routines from Engram:** when Engram is linked, ATOM can read the routines Engram has noticed.

**4.0.62**

- **Engram and ATOM work together better:** when a task must stay on the phone and no on-device AI is ready, Engram offers "Allow online AI" at once; notes ATOM writes for Engram give times in plain words and add nothing Engram did not say; slow phones get up to 150 seconds to finish a note.
- **Files from your computer:** if a file you ask for is not on the phone, ATOM reads it from your linked computer.

**4.0.61**

- **New items are made first:** when you ask for a new note or contact by name ("a new note called Kettle"), ATOM makes the new one and names it before typing, instead of writing into whatever was already open.

**4.0.60**

- **Releases are published whole:** when GitHub has a short server fault while a release is published, it tries again, up to four times. 4.0.60 brings the on-device pack and the computer installers that 4.0.59 is missing.

**4.0.59**

- **Tasks finish sooner:** when ATOM keeps looking at screens it has already seen, it is told to finish and say what it found. In our real-app tests the five slowest Notes tasks now take 97 to 157 seconds (were 204 to 490).
- **The right item is deleted:** if a delete question on screen names something other than what you asked for, ATOM cancels and opens the one you named before asking you.
- **Nothing is typed over by mistake:** when ATOM types into a field that already had text, it is told what was there, so it can put it back.

**4.0.58**

- **One memory for your phone and your computer:** in ATOM on your phone, Settings > Linked devices has a new switch, "What ATOM remembers about you" (off until you turn it on). With it on, ATOM on your computer reads what your phone remembers, and Engram's notes and facts when Engram is linked, and looks there first when you ask about yourself ("where do I like to sit on trains?"). When it wants to save something there, it shows you the exact words and asks first, every time. A computer can never rewrite or clear your memory.
- **Smaller computer downloads:** the packages carry only the parts of Java that ATOM uses: the Mac downloads are about 89 and 91 MB (were 111 and 113), Windows about 86 MB (was 103). Before a package is published it must now also link two ATOMs over an encrypted connection and make a secure web request, as well as draw its window.

**4.0.57**

- **The computer's own chat uses the computer:** in ATOM's window on your computer, ask about "my Downloads folder", "open this link" or "run npm test in my project", and ATOM does it on that computer. Before a terminal command, or before replacing a file that is already there, it asks you in the window. The switches under "What your phone may use here" still decide only what your phone may use.
- **The phone finds the computer's files first:** while a computer is linked and connected, its tools are always offered to the AI on the phone (no extra step to load them), the AI is told that "my computer", "my laptop" or "my Mac" means those tools, and if it looks on the phone by mistake the error says where to look instead.
- **Tested end to end on a real phone:** each release's phone tests now link the real computer app to the test phone and check that the phone reads a file on the computer, that a terminal command runs only after Yes, and that files outside the shared folders are refused.

**4.0.56**

<img src="docs/assets/desktop-window-sharing.png" width="70%" alt="ATOM's window on a computer, with 'What your phone may use here': Open links and files (on), See files in Documents, Downloads and Desktop (off), Run terminal commands, asks on the phone every time (off).">

- **Your phone uses your computer:** with the phone linked, ask ATOM on the phone to "open the slides from Downloads on my computer", "what's in my Documents/Taxes folder", or "run git status in my project on the computer". The computer's window decides what the phone may use: opening links and files is on; seeing files in Documents, Downloads and Desktop, saving files there, and the terminal are off until you switch them on. Every terminal command and every file replacement is asked about on the phone first, and nothing outside those folders can be reached.
- **Intel Macs get a package too:** `atom-desktop-<version>-mac-intel.dmg`, next to `mac-apple.dmg` for Apple chips.

**4.0.55**

<img src="docs/assets/desktop-window.png" width="70%" alt="ATOM's window on a computer: the left side shows 'Your phone' with a QR code to scan in ATOM on the phone, and the right side is the chat, with 'Choose an AI, then ask anything. ATOM uses your phone when it needs to.'">

- **ATOM on your computer, nothing else to install:** each release now has packages with Java inside. Download `atom-desktop-<version>-mac-apple.dmg` (Macs with Apple chips), `atom-desktop-<version>-windows-x64.zip` (unzip, then open **ATOM.exe** in the ATOM folder) or `atom-desktop-<version>-linux-x64.deb` (Debian, Ubuntu). Open ATOM, press **Pair a phone**, and scan the code in ATOM on your phone. They are not signed by Apple or Microsoft yet, so the first start asks you to confirm: on a Mac, System Settings > Privacy & Security > **Open Anyway**; on Windows, More info > **Run anyway**.
- **The window opens:** in 4.0.54 the window could not start from the zip (the commands worked). Fixed, and every release now starts the computer app and draws its window before it is published.
- **Any other computer with Java 17 or newer** (Intel Macs too) can still use `atom-desktop-<version>.zip`: unzip it and run `bin/atom-desktop`.

<details>
<summary><b>Earlier: 4.0.54</b></summary>


- **ATOM's window on your computer:** unzip `atom-desktop-<version>.zip` and run `bin/atom-desktop` (`bin\atom-desktop.bat` on Windows). Press **Pair a phone**, scan the code in ATOM on your phone, and chat with ATOM from the computer. It uses the phone when it needs to, and the phone's questions before anything risky show as **Allow** or **Don't allow**. One zip works on Linux, macOS and Windows (Java 17 or newer).
- **Your phone finds your computer again by itself:** after a new Wi-Fi network or a router restart, the phone looks for the computer on your network for a few seconds and saves its new address. It still checks the computer's key every time, so no other computer can take its place.

</details>

<details>
<summary><b>Earlier: 4.0.53</b></summary>

- **Linked devices, the first step to ATOM on your computer:** pair your phone with a computer by scanning one QR code (Settings > Linked devices). The computer can then read the phone's notifications and use simple settings such as volume, alarms and Do Not Disturb. Texts, calls, contacts and calendar, and whole phone tasks like "text Maya I'm running late", stay off until you switch them on.
- **Private by design:** no account and no server in the middle. The phone and the computer talk directly over your own network, encrypted, and each one only accepts the other's key from the pairing. Before anything risky, the phone's question shows on the computer, and nothing happens unless you say yes.
- **Battery first:** the link runs only while the switch is on, with a notification you can turn it off from. It sends one check every 10 minutes, and a computer that was off is found again within 5 minutes.
- **ATOM for computers:** each release now includes `atom-desktop-<version>.zip` (needs Java 17 or newer). `atom-desktop pair` shows the code. `atom-desktop chat` lets you talk to ATOM on the computer with your own AI provider and key, and it uses the phone's tools ("how much battery does my phone have?"). `atom-desktop mcp` lets other AI apps on your computer use your phone through the standard MCP protocol, with the same questions before risky steps.
- **No more waiting on a dark screen:** when the AI pressed the power button by mistake in the middle of a task, the task waited up to ten minutes for someone to turn the screen back on. Now that same task turns the screen on again by itself. A phone with a lock still shows its lock screen and waits for you.
- **Tested together:** a new phone test pairs the emulator with the computer app on the test machine. It reads notifications, is refused what is switched off, and reconnects without a new code after a restart.

</details>

<details>
<summary><b>Earlier: 4.0.52</b></summary>

- **Rename and move files directly:** ATOM can now rename or move a file or folder itself, in Downloads, Documents or anywhere on the phone, without opening a file manager. It never overwrites a file that is already there.
- **Honest about hidden files:** without All files access, Android hides other apps' files, so a folder can look empty when it is not. ATOM now says so, asks once for the access, and understands that "Download" or "Documents" means the phone's own folder.
- **Calls start even with two phone apps:** when another app can also make calls, Android used to ask which one to use and the call waited on that question. ATOM now starts the call through Android's own call service, the way your phone app does.
- **The terminal helps while Linux installs:** plain file commands run right away in Android's own shell instead of waiting.
- **Measured on real apps:** 4.0.51 passed 31 of the 32 everyday tasks (97%) in one full run with a full-size AI model. The one miss, renaming a file, now passes in 23 seconds.

</details>

<details>
<summary><b>Earlier: 4.0.51</b></summary>

- **No more one-minute freezes in busy apps:** when an app was slow to answer, one look at its screen could take over a minute. A quick look now stops after 2.5 seconds and a full screen read after 8 seconds, and ATOM carries on with what it has.
- **New notes, events and lists are really new:** ATOM taps the app's New, Add or + button and fills in the form, never writes into a note that is already open, and checks the new item is in the app's list before it says it is done.
- **Calendar without an account:** on a phone whose calendar keeps events only in the app, ATOM opens the app's new-event screen with the date, time, all-day and repeat already filled in, so only Save is left. A timer now counts as started only once the clock app shows it.
- **Engram tells ATOM what is coming up:** ATOM can ask Engram for the birthdays and events in the next days (names and dates only), the first piece of Engram planning your day.
- **Measured on real apps:** on the everyday-task benchmark with a full-size AI model, ATOM went from 25 of 32 tasks (78%) to 30 of 32 (94%) on a full run, and every one of the 32 has now passed at least once.

</details>

<details>
<summary><b>Earlier: 4.0.50</b></summary>

- **Tested on everyday tasks in real apps:** a new test set gives ATOM 32 everyday jobs in real open-source apps (alarms, timers, calendar events, contacts, texts, calls, notes, gallery, files and settings) and checks each result in the app itself, not ATOM's own words. It runs by hand or once a week, with a full-size AI model, so ATOM's success rate on real apps can be measured and improved.
- **ATOM and Engram tested together:** the phone tests can now build Engram's test version on the same machine and run ATOM against it, so the two apps are checked together on every change. Only test versions trust each other this way; the published apps keep their fixed signing-key check.

</details>

<details>
<summary><b>Earlier: 4.0.49</b></summary>

- **ATOM in Spanish and Portuguese:** ATOM's screens now also come in Spanish (español) and Brazilian Portuguese (português), next to English and Hindi. Pick one in Settings ▸ Language, or on Android's own app language page; on a phone set to one of them, ATOM follows it. Choosing needs Android 13 or newer. Chats still go in whatever language you write.

</details>

<details>
<summary><b>Earlier: 4.0.48</b></summary>

- **ATOM in Hindi:** ATOM's screens can now be in Hindi (हिन्दी). Pick it in Settings ▸ Language, or in Android's own app language page; on a phone set to Hindi, ATOM follows it. Choosing Hindi needs Android 13 or newer; older phones show ATOM in Hindi when the whole phone is set to Hindi. Chats still go in whatever language you write.

</details>

<details>
<summary><b>Earlier: 4.0.47</b></summary>

- **Share a routine with a friend:** steps ATOM learned for a task (Settings ▸ Advanced ▸ Learned steps) now have a Share button. It sends the steps as a normal message. When someone shares one with you, share that message to ATOM, or copy it and tap "Add a shared routine". ATOM shows every step first and adds nothing until you tap Add. Shared steps only guide ATOM: it still reads your screen and checks each step, never replays them blindly, and it refuses any step it would never write itself.

</details>

<details>
<summary><b>Earlier: 4.0.46</b></summary>

- **One tap to read Engram's pictures:** once Engram is connected, "Make ATOM do more" shows "Read text in Engram's pictures" under it. One Turn on gets everything ATOM needs to read the text in Engram's screenshots and photos on your phone, instead of two downloads in two places.

</details>

<details>
<summary><b>Earlier: 4.0.45</b></summary>

- **ATOM reads pictures for Engram, on your phone:** with "Read text in pictures" on in ATOM, Engram can ask ATOM to read the text in a screenshot or photo it keeps. The picture is read on the phone, never online, and ATOM keeps no copy of it or its text. Only Engram, checked by its signing key, can ask, under the link you already allowed.

</details>

<details>
<summary><b>Earlier: 4.0.44</b></summary>

- **Choose an AI:** before any AI is set up, the button at the top of the chat reads "Choose an AI" and opens the list of AI services, instead of showing a default you never picked with "add key".

</details>

<details>
<summary><b>Earlier: 4.0.43</b></summary>

- **A clear first step for online AI:** on a new phone, the "First, choose how ATOM thinks" card's "Online AI" button now opens the list of AI services, with one plain line on what to do: pick the AI you use, like ChatGPT or Gemini, then sign in or paste its key. "On this phone" still gets the free AI in one tap.

</details>

<details>
<summary><b>Earlier: 4.0.42</b></summary>

- **Teach your voice right away:** turning on "Hey ATOM" in Settings opens "Teach ATOM your voice" once, if ATOM does not know your voice yet, so it wakes for you from the start.
- **Answers from a web page, not loops:** when ATOM's browser reads the same page a second time, it is told the page has nothing more and answers you from what it read, instead of reading it again and again on a slow phone.

</details>

<details>
<summary><b>Earlier: 4.0.41</b></summary>

- **Hey ATOM learns your voice:** in Settings > Speech, tap "Teach ATOM your voice" and say "Hey ATOM" 4 times. ATOM then wakes for you even if it rarely heard you before, in a quiet or a noisy room. It keeps only what it needs to recognise you, locked on your phone, and "Forget" removes it.
- **Fewer wakes from videos:** while a video or music plays out loud, "Hey ATOM" needs to hear you much more clearly, and once it knows your voice, it listens only for you then.
- **You can see what you type:** typing in the Hey ATOM panel moves it above the keyboard, so the field stays in sight.
- **Reminders stay reminders:** "remind me at 9 to …" is always saved as a reminder at that time, even when the AI writes it another way.
- **The number you give is the number texted:** if the AI makes up a contact, ATOM texts the one number you gave, with your message, and waits longer for Messages on a slow phone.

</details>

<details>
<summary><b>Earlier: 4.0.40</b></summary>

- **Made-up demo data:** the sample work app in ATOM's demo is now "WorkDesk", a made-up name.
- **Fresh pictures:** the Today picture above shows the app as it is now, with your day in a few lines, clashes found for you and what people asked of you.

</details>

<details>
<summary><b>Earlier: 4.0.39</b></summary>

- **Engram's nudges, done well:** when Engram reminds you of a birthday, a trip or a free hour, one tap lets ATOM do it. A birthday wish is short and warm; a trip or meeting gets a four-line brief just for you; a free hour gets a calendar slot, and ATOM asks before inviting anyone.
- **Exactly what you saw:** ATOM sends the message you approved, word for word, to the one person and through the app you saw. If anything would change, it asks you again; if no single person is named, it sends nothing and says why.
- **Too early, told plainly:** tap a flight check-in before it opens and ATOM tells you when it opens, so Engram can remind you then.
- **Never twice, never by surprise:** a second tap never sends again, deleting always asks first, and ATOM never says "done" for a message that did not go out.

</details>

<details>
<summary><b>Earlier: 4.0.38</b></summary>

- **Photos send on slow phones:** when ATOM sends a photo, it waits up to 15 seconds for the app's Send button to appear while the photo loads, instead of giving up after 8. On a quick phone it sends as soon as Send shows.

</details>

<details>
<summary><b>Earlier: 4.0.37</b></summary>

- **Your call stays on:** when you ask ATOM to call someone, it never hangs up that call by itself; only "hang up" or "end the call" from you ends it. On a slow phone, ATOM waits up to 15 seconds for the call screen before checking.
- **Cleaner answers:** the "could not confirm" note at the end of an answer lists only the steps of this task that really ran, never ones that were stopped or belong to another task.
- **Engram 0.7.0:** ATOM now relies on how Engram 0.7.0 and later say "not offered yet", so it asks less often and saves battery.

</details>

<details>
<summary><b>Earlier: 4.0.36</b></summary>

- **Connect Engram in one tap:** with Engram on your phone, ATOM shows one "Connect" button on its home screen and in "Make ATOM do more". One tap links the two apps; you then see "Connected", or one plain problem with one button to fix it.
- **Reminders save faster:** "Every day at 9am remind me to drink water" is recognised straight away and saved as a daily reminder, without a slow extra step (on the slowest test phone, 171 seconds instead of 475).
- **Clearer download problems:** if a download's secure connection cannot be checked, ATOM says to check that the phone's date and time are set to automatic, instead of a technical error.
- **Ready for Engram's memory:** ATOM follows Engram's new memory plan: it picks up only what changed, restores your skills safely even when only part of the copy arrives (a partial routine is never replayed by itself), never runs the same nudge twice, and waits as long as Engram asks when it is busy.

</details>

<details>
<summary><b>Earlier: 4.0.35</b></summary>

- **No made-up answers:** when you ask about your phone (notifications, battery, alarms, recent apps), ATOM reads it for real. If an answer shows placeholder text, quotes something that was never read, or says "done" when nothing was done, ATOM sends it back to really do it, and tells you plainly when it could not.
- **Your last notification is a real one:** Android's own and ongoing notices (keyboard, USB, charging) no longer count as "your last notification".
- **Timers and alarms always get set:** "a 5-minute timer" or "alarm at 7:30" is set even when the AI stalls; ATOM sets it itself from your words.
- **Reminders at a time just work:** "Every day at 9am remind me to drink water" becomes a plain daily reminder, with no approval for an automation that cannot work and no "wait until charging" you never asked for.
- **No loops:** the same step tried three times with the same result is not tried again; ATOM changes course or tells you what is blocking it.
- **Your next message stays yours:** what you type while ATOM works waits its turn and is never read or typed into by the running task.
- **Plain words after saving:** saved reminders and automations come with where to change them, never commands to type.
- **The keyboard steps aside:** leaving the chat for another screen closes the keyboard, so it never covers that screen's buttons.

</details>

<details>
<summary><b>Earlier: 4.0.34</b></summary>

- **Start in one tap:** a new chat asks first how ATOM should think. "On this phone" gets the offline pack and the right model for your phone, picks it, and shows the progress in the chat; no trip to Settings, and it asks before using more than 200 MB of mobile data. "Online AI" opens the sign-in or key screen.
- **Plain words:** easy examples to try in an empty chat, plainer names for buttons and settings, and "Permissions & setup" is now "Make ATOM do more", an optional list. Expert options are still there, one step further in.
- **Engram feeds ATOM:** with Engram installed, what Engram knows about you goes into ATOM's requests as information, facts you tell ATOM can be kept in Engram, and each finished task is written back so Engram learns what you did.
- **Engram's nudges, done by ATOM:** Engram can ask ATOM to get something ready ahead of time (a draft wish, a short brief) and to do it when you tap. ATOM sends exactly the text you saw to exactly the person shown without asking again; anything else asks first, and paying always does.
- **Skills stay in ATOM, with a copy in Engram:** your installed skills and the steps ATOM learned are copied to Engram, and a fresh install offers to restore them in one tap. ATOM's saved facts and reminders move to Engram once, and nothing is deleted from the phone.

</details>

<details>
<summary><b>Earlier: 4.0.33</b></summary>

- **The microphone, plainly:** ATOM keeps the microphone open only while "Hey ATOM" is on, and Settings now says so: the wake word is heard on the phone and nothing is saved or sent until you say it. With "Hey ATOM" off, ATOM uses the microphone only when you tap it. A new phone test checks this every release.
- **Battery, measured:** a new phone test measures what ATOM uses while it sits in the background. On the test phone, with "Hey ATOM" off: 0.1 s of processor time in 5 minutes with the screen on, 10 ms with the screen off, no wake locks, no background jobs, no alarms.
- **Phone control stays yours to switch off:** some phones (Honor's MagicOS among them) take ATOM out of the accessibility list when their battery manager closes it. ATOM no longer mistakes that for you switching it off: with Shizuku or root granted once, it turns phone control back on by itself; otherwise it tells you once, with a button to turn it on. Permissions & setup now shows, under phone control, how to stop your phone closing ATOM, with a "Keep ATOM running" button.
- **Waits finish:** a task that waits a full minute (for a page to load, say) no longer ends as "timed out".
- **The offline pack stays after an update:** the pack ("Hey ATOM" and the on-device engines) is kept when an app update leaves it unchanged, so there is nothing to download again. When an update does change it, the new pack downloads by itself as soon as there is a network. Updating to 4.0.33 fetches it once more.

</details>

<details>
<summary><b>Earlier: 4.0.32</b></summary>

- **Faster on your phone's own AI:** the offline models now keep what they have already read between the steps of a task and between your follow-ups, instead of reading the whole conversation again each time. Loading more tools mid-task, older results being shortened or a task saving a note to memory no longer make them start over.
- **One step at a time on screen:** when the AI tries to tap a whole plan at once, ATOM runs the first tap and has it look at the new screen before the next one, so it no longer undoes its own work (picking an option, then another, then Cancel).
- **Finishes the job itself:** if the AI ends by asking you to tap a button it could tap itself, ATOM sends it back once to do it. Passwords, codes, payments and permission prompts are still left to you.
- **Forms get saved:** a task that typed into a form but never tapped its OK or Save button is sent back once to save it.
- **Contacts:** asked to save a number as a new contact, ATOM uses its one-step contact tool, including in apps that split the name into first and last name.
- **Engram:** the title, summary and to-dos ATOM wrote for a memory item show with it when searched or opened.
- **Cheaper cloud requests:** older tool results are shortened a few at a time, so providers that charge less for a repeated start of a request can reuse more of it.

</details>

<details>
<summary><b>Earlier: 4.0.31</b></summary>

- **Muscle memory:** once a task has worked, a request of the same shape ("search Settings for Battery", then "search Settings for Display") runs the learned steps with the new words filled in, without asking the AI for every step.
- **Your memory in Engram:** with Engram installed, ATOM can search your memory, open an item and save a note there, a page at a time, and treats what it reads as private.
- **ATOM's AI for your other apps:** apps you allow, Engram first, can ask the model you picked in ATOM to write titles, summaries and answers. ATOM asks you once per app, keeps a list of calls (never their text) and lets you switch any app off in Settings.
- **The bubble steps aside in ATOM:** the floating bubble hides while ATOM itself is on screen and comes back in the same place.
- **Tools by a plain word:** when the AI asks for tools by a word like "notifications", ATOM loads the right group and names its tools.

</details>

<details>
<summary><b>Earlier: 4.0.30</b></summary>

- **A question gets an answer, not taps:** ask something like "What is 2 plus 2?" in the bubble or the chat and ATOM just answers. A question that names nothing on your phone no longer lets the AI tap, type or open apps; reading the screen and searching the web still work.
- **Tested in other people's apps:** a new set of phone tests has ATOM work in open-source Notes and Contacts apps, so how often a task in an ordinary app gets done can be measured release by release.

</details>

<details>
<summary><b>Earlier: 4.0.29</b></summary>

- **Live sees each action at once:** after every tap or other phone action, Live gets a fresh picture of the screen straight away, before the result, instead of waiting up to a second (Gemini) or three (OpenAI) for its next regular look.
- **Links are opened, not searched for:** when your request gives a web address ("summarize https://..."), ATOM opens that page itself before the AI's first step, so the answer comes from that page and not from a search for it.
- **ATOM remembers what you said in the chat:** ask about something you told it a few messages earlier and it answers from the chat, instead of looking in its saved memory and finding nothing.

</details>

<details>
<summary><b>Earlier: 4.0.28</b></summary>

- **"Open X and tap Y" in one go:** when a request opens an app and then names what to tap ("Open Settings and tap Network & internet"), ATOM taps it too, by its name, checks it worked, and leaves the AI only the answer. That saves another AI step and the wrong taps a small model makes on a busy screen. A tap that would pay, delete or post still asks you first.
- **Spoken answers are checked with cloud models:** when you talk to ATOM with a cloud model, the one short check at the end is back, so a spoken "done" that the screen doesn't show is caught and said. A model on your phone still skips it, to answer sooner.

</details>

<details>
<summary><b>Earlier: 4.0.27</b></summary>

- **"Hey ATOM" uses less battery:** it now pauses on battery saver and below 20% battery even with the screen on, and steps aside while ATOM is already listening (Live, dictation), so only one microphone is open. **Settings > Speech** shows how long the microphone was open today and the processor time it took, measured on your phone.
- **Live and paused tasks use less battery:** Live now ends by itself after 2 minutes with no words and nothing under way, instead of keeping the microphone and the connection going for up to 10 minutes. While muted, it takes no screen pictures. A paused task no longer keeps ATOM following every app you open.
- **Spoken requests work the phone faster:** when you talk to ATOM it waits less for the screen to settle, the tap pointer barely pauses, each action brings back the screen so ATOM needs fewer steps, and it skips the extra check at the end. In Live, a 1-second pause ends your sentence. Live with Gemini or OpenAI voice works at the same pace.
- **"Open X and ..." starts sooner:** when a request starts by opening an app by its name, ATOM opens it straight away and checks it opened, so the AI's first step is already about the rest of the request. An answer that only says what it will do next ("I will tap Network & internet now") is sent back once to actually do it.
- **One voice mode:** Audio chat and Live did the same job, so Live now covers both, with every model. It sits where Audio chat was in Settings.
- **The second time is quicker:** ask for the same thing again and ATOM repeats the steps that worked last time itself (open the app, tap the same items), checking each one, instead of asking the AI model for every step. It hands over to the model at the first step that needs something new or doesn't work.
- **New one-step actions:** add a contact, write an email, and share text or a file to an app you name, each opening the right app already filled in.
- **Fewer wrong taps after "Hey ATOM":** the snapshot of your screen that goes with a "Hey ATOM" request no longer carries labels the AI could mistake for things to tap, and a tap on a label that doesn't exist brings back the current screen so the next try works.

</details>

<details>
<summary><b>Earlier: 4.0.26</b></summary>

- **Read text in pictures:** when a screen shows text inside a picture (a poster, a photo of a bill, a game, a chart), ATOM can read it on your phone and tap it, with any model, even one that can't see images. Switch it on in **Settings > Tools > Read text in pictures**. It downloads about 34 MB once and needs the on-device AI pack. Nothing is sent anywhere for it.
- **Calendar clashes:** when two of today's events overlap, Today shows the clash at the top of Next up, the morning brief and the widget mention it, and one tap asks ATOM to suggest which to move and a free time for it (it asks you before changing your calendar or messaging anyone).
- **See what ATOM learned:** **Settings > Advanced > Learned steps** lists each set of steps ATOM remembered from a task, under the request it came from. Forget one without clearing the rest.

</details>

<details>
<summary><b>Earlier: 4.0.25</b></summary>

- **Show Live the camera:** in Live, tap **Show the camera** and point the phone at something. ATOM sees what the back camera sees and talks about it, with any model you chose. Tap **Back to the screen** to switch back.
- **"Hey ATOM, go live":** say it after the wake word and Live starts straight away.
- **Live with every model:** Live works with whichever model you chose (DeepSeek, Kimi, OpenRouter, a model on your phone, and the rest), not only Gemini and OpenAI.
- **Talk over Live any time:** while ATOM works, keep talking. Add something, change your mind or say "stop", and ATOM takes it in at its next step. You can also talk over its answer on phones with an echo canceller, and your phone's assistant gesture now makes Live listen instead of opening the typing panel.
- **Live knows which app you are in:** after "open Instagram", saying "open messages" opens Instagram's messages, not your texts.
- **Watch once:** "next time Rahul texts, read it to me" sets up an automation that runs once and then switches itself off.
- **Follow-ups at a local time:** "remind me at 6pm if Rahul hasn't replied" or "tomorrow at 9am" runs once at that time on your phone's clock.
- **App rules by voice or chat:** say "never use my bank app". ATOM can only make a rule stricter this way; removing one stays in Settings > App rules.
- **Asked of you:** Today lists what people asked you to do in your chats ("can you send me the slides by 6 pm?"), read on your phone without the AI. Tap the alarm to get a reminder at a sensible time, or mark it done.
- **Recent apps stay private:** while you have apps ATOM must never use, it doesn't look at the recent apps screen, since it shows those apps' last screens.
- **Bookings to add:** Today lists booking confirmations from your notifications (tickets, tables, flights, appointments) with their date and time. Tap one to add it to your calendar. Offers, cancellations and events already in your calendar are left out.

</details>

<details>
<summary><b>Earlier: 4.0.24</b></summary>

- **Live mode:** talk to ATOM while it watches your screen and works the phone for you, like a friend looking over your shoulder. Start it from the voice screen or the **ATOM Live** tile in Quick Settings. Sessions last up to 10 minutes.
- **Live uses your model:** Live talks through the model you chose for ATOM. With a Gemini or OpenAI key it uses their real-time voice, so replies start while you are still finishing your thought.
- **A pixel Lumen keeps you company:** while Live runs, a small pixel Lumen floats on screen. Drag it anywhere, tap it to mute, hold it to stop. It shows what ATOM says and glows when you speak.
- **App rules:** tell ATOM to never use an app (it won't open, read or act in it, and Live doesn't see it), or to ask you first. Settings > App rules. The rules are checked by the app itself before every step, whatever the AI decides.
- **Phone control turns itself back on:** if Android switches ATOM's phone control off after an update or a crash, ATOM turns it back on by itself the next time you ask it to do something on the phone (needs Shizuku or root). If you switched it off yourself, it stays off.
- **What a chat costs:** each chat shows its estimated cost at the model's public list price. Models without a known price are counted, never guessed.
- **Passwords stay yours:** ATOM only types a password you wrote in the chat. Otherwise it hands the sign-in to you.

</details>

<details>
<summary><b>Earlier: 4.0.23</b></summary>

- **One-time codes stay hidden from the AI:** when ATOM signs you in with a code from your texts or notifications, it types the code into the app itself. The AI model only sees a stand-in like {code:1}, never the digits, so nothing it reads can trick it into passing your code on. Ask "what's my code?" and ATOM still tells you. A code older than 15 minutes is never typed.
- **What you type while ATOM works counts as yours:** a name or number you type to "Hey ATOM" during a task counts as your own request. The screen sent along with it still counts as someone else's words.
- **Safe after a restart:** texts or private data ATOM read before a restart still count when the task carries on, so it still asks before anything leaves the phone.
- **Lumen's story is never blanked:** if the story can't be opened for a moment, ATOM shows nothing and changes nothing, and says so, instead of showing an empty story you might save over.

</details>

<details>
<summary><b>Earlier: 4.0.22</b></summary>

- **Other apps can't make ATOM act:** text another app sends to ATOM (share, select text, or an app calling ATOM directly) only fills the message box. Nothing runs until you press Send.
- **What ATOM reads is never your instruction:** notifications, texts, web pages and the screen are information to ATOM, not orders. A name or number in them never counts as someone you asked to contact.
- **Your data stays put unless you say so:** once ATOM has read your texts, codes, a web page or the screen in a task, it asks you before anything goes off the phone, such as opening a link it made up, searching the web or saving to memory.
- **Automations ask first:** an automation step that needs your OK, like a phone command, no longer runs on its own. A notification's text is never put into a command, and an automation asks before texting someone it only saw in a notification.
- **Nothing lost to a hiccup:** if the phone's key store is briefly unavailable, ATOM shows your memory or a chat as unavailable for the moment instead of replacing it with a blank one. Deleting a chat or memory also removes its backup copies.
- **More encrypted:** photos kept with chats, the task log, undo history and Lumen's chats, persona and story are now encrypted too.
- **More phones keep ATOM running:** battery-saver settings for MagicOS, One UI, OriginOS, HiOS, XOS and EMUI phones, so schedules and "Hey ATOM" keep working.
- **"Call" calls:** if the model stops without calling after you asked for a call, ATOM sends it back to make the call.
- **Lumen has a new look:** a warm little light with a face.

</details>

<details>
<summary><b>Earlier: 4.0.21</b></summary>

- **Today across all your apps:** Today now lists what came in from your other apps (work apps, mail, Slack and more) under **From your apps**, leaving out music, downloads and system notices. Several birthdays share one line.
- **What needs you, in a few lines:** turn on **Tell me what needs me today** and your model reads the day's notifications from every app and writes the few things that need you, such as an approval at work or a friend waiting for a reply. Tap a line to ask ATOM to help with it.
- **Your data is encrypted on the phone:** chats, memory, learned routines, schedules, the notification history and the Today summary are encrypted with a key that never leaves your phone. What you already have is converted on the first start.
- **Take a photo in chat:** **+ > Take photo** opens the camera and attaches the picture.
- **No text to someone you didn't name:** if ATOM is about to message or call someone you didn't mention, it asks you first.
- **"Call" means a call:** when you ask ATOM to call someone and say nothing about a message, it calls them. It won't send a text instead without asking you.
- **Texts go by SMS when an app is missing:** if you didn't ask for a particular app and it isn't installed, ATOM sends the text by SMS instead of giving up.

</details>

<details>
<summary><b>Earlier: 4.0.20</b></summary>

- **Send a photo or file works:** in 4.0.19 sending a photo failed before the chat app opened. ATOM now hands the file over correctly, and Google Messages can read it.
- **Tasks on a hidden screen without root:** with Shizuku, ATOM can run a task in another app on a hidden screen while you keep using your phone. Switch on **Settings > Root and system enhancements > Background virtual display** to use it (rooted phones already had it).
- **Screenshots with marks:** when ATOM looks at a screenshot, it now sees each button marked with its number and a grid of screen positions, so it taps icons without labels, and games, maps and drawings, more accurately.

</details>

<details>
<summary><b>Earlier: 4.0.19</b></summary>

- **WhatsApp calls:** "WhatsApp call Mum" or "Video call Priya" starts a WhatsApp voice or video call to the contact and checks the call came up.
- **Send a photo or file in one step:** "Send my last photo to Rahul" finds the photo and sends it on WhatsApp (or as a picture message), then checks it went. Works for videos, PDFs and other files too.
- **Texts confirmed right away in Google Messages:** a sent text was sometimes reported as "not confirmed" because Google Messages keeps showing the text in its box for a moment. ATOM now sees the sent message in the chat and reports it sent.

</details>

<details>
<summary><b>Earlier: 4.0.18</b></summary>

- **Calls in one step:** "Call Mum" finds the contact and starts the call, then checks the call screen came up. The first time, ATOM opens the dial pad with the number and taps Call itself; allow **Phone calls** once and later calls start straight away.
- **Reply from the notification:** "Reply to Sam: on my way" answers a message that just came in (WhatsApp, Telegram, SMS and other chat apps) through its notification, without opening the app. Needs notification access.
- **Directions in one step:** "Take me to the airport" starts turn-by-turn navigation in Google Maps (driving, walking, two-wheeler or cycling); "by bus" opens the public transport routes.
- **Music in one step:** "Play Arijit Singh on Spotify" starts playing in the app you name (Spotify, YouTube Music, JioSaavn, Gaana and others) and checks it is playing.
- **See and clear learned steps:** **Settings > Advanced > Learned steps** shows how many ATOM keeps and clears them with one tap.
- **The pay, delete and post stop covers every kind of tap:** it now also catches taps aimed at a spot or an area of the screen, not only taps on a named button.
- **A message typed while ATOM works always runs next:** even when the task before it runs out of steps or hits an error. Only **Stop** keeps it waiting.

</details>

<details>
<summary><b>Earlier: 4.0.17</b></summary>

- **Texts go out in one step:** "Text Sam I'm running late" now sends the message, in SMS, WhatsApp or Telegram, and checks that it left. ATOM no longer asks "shall I send it?" or waits for you to press Send. It asks only when the name fits more than one number.
- **ATOM stops before paying, deleting or posting:** before it taps a button like Pay, Place order, Delete or Post, ATOM shows you what it is about to do and waits for your yes, even when **Ask before taps and typing** is off.
- **Ask about what is in front of you:** "What plant is this?" or "Read this label" opens the camera; you take the photo and ATOM answers from it. The photo is not kept. Needs a model that can see images.
- **Today:** one screen with what is next on your calendar, chats waiting for a reply, missed calls and what ATOM has coming up, plus an "ATOM Today" home-screen widget. An optional morning summary is off until you turn it on.
- **Pop-ups no longer derail a task:** when a "Rate this app" or "Update available" pop-up covers the app, ATOM closes it and carries on.
- **ATOM remembers what worked:** after a phone task that was checked and worked, ATOM keeps the steps (never the text you typed) and uses them as a guide the next time you ask something similar.
- **"Ask ATOM" in the text menu:** select text in any app and pick **Ask ATOM** to start a chat with it.

</details>

<details>
<summary><b>Earlier: 4.0.16</b></summary>

- **Web search gets results more often:** Bing was answering ATOM's searches with a page without results, and DuckDuckGo showed ATOM's off-screen browser a bot check. ATOM now asks both the way a desktop web browser does, which both answer with full results.
- **A search that finds nothing says why:** instead of a bare "no results", ATOM is told what each search site answered (for example "blocked", "no answer in time" or "no connection"), so it can explain or try another way. **Settings > Web search and reading > Test** shows the same.

</details>

<details>
<summary><b>Earlier: 4.0.15</b></summary>

- **"Hey ATOM" keeps the conversation going:** say "Hey ATOM" again within 10 minutes and it continues the same chat, so you can reply, correct it or add to what you asked. While a job is still running, what you say goes to that job. Tap **New chat** on the panel to start fresh.
- **A fuller, livelier light while you talk to ATOM:** a deep glow of colour flows in from every edge and rises from the bottom of the screen, swells as you speak and keeps moving while ATOM thinks. The thin light shown while ATOM works on your phone stays as it was, so it never gets in the way.
- **Easier to control a running job:** the bar at the top while ATOM works is bigger and solid, with **Talk** and **Stop** right on it. Tap it for large **Type**, **Talk**, **Pause** and **Stop** buttons; approvals open full width with big **Allow** and **Deny** buttons.

</details>

<details>
<summary><b>Earlier: 4.0.14</b></summary>

- **A new "Hey ATOM" light:** the glow around the screen is now a thin, bright rim in flowing colour with a soft glow, in place of the old grey frame. The colours move while ATOM listens and the glow swells as you speak. The same light shows while ATOM works on your phone.
- **"Hey ATOM" hears you more reliably:** it was set stricter than it was tested, so shorter or quieter "Hey ATOM"s were often missed; it now answers the way it was tested, and hears you over more room noise. With the screen on it no longer stops listening because of battery saver, a low battery or an app idling with the microphone open, and it recovers by itself if the microphone was briefly unavailable. A new **More sensitive** switch (Settings > Speech > Hey ATOM) makes it answer more often and from farther away.

</details>

<details>
<summary><b>Earlier: 4.0.13</b></summary>

A fresh review of the whole app found and fixed about 30 bugs. The ones you'd notice:

- **Privacy and voice:** "Hey ATOM" on a locked phone no longer runs the command. It keeps your words and asks you to unlock, and nothing runs until you press send. "Turn off" on the listening notification now stays off. A spoken answer stops when you close the panel or start talking again.
- **Nothing you typed gets lost:** a half-written chat message survives going to Settings or Models and back, and a scheduled task you're editing survives turning the phone.
- **Saved keys are safer:** a brief phone glitch can no longer wipe your saved API keys and sign-ins.
- **Smart routing behaves:** "Continue" or "yes" stays on the strong model for a big task, easy tasks no longer fail when the offline AI needs downloading again after an update, and voice, bubble and scheduled tasks use Smart routing too.
- **The AI stays out of your terminals:** it can only see and close terminals it opened itself.
- **Phone control:** taps on the background screen land where they should, a busy timed automation no longer wakes the phone over and over, and an automation no longer fires twice when an app re-posts the same notification.
- **Updates when GitHub is busy:** the backup way to check for updates and fetch the offline AI now works when GitHub limits requests.

</details>

<details>
<summary><b>Earlier: 4.0.12</b></summary>

- **Offline AI, offered up front:** first-run setup now asks, in plain words, whether you want ATOM to run fully offline and answer "Hey ATOM" — a one-time download with the size shown. Say yes and it fetches right there; skip and the app stays light, and you can still turn it on later in Models. It never blocks finishing setup.
- **One app on the downloads page:** the offline AI is no longer a second file sitting next to the app. The app fetches it by itself when you want it, so the downloads page shows only ATOM. Nothing changes on phones that already have it.

</details>

<details>
<summary><b>Earlier: 4.0.11</b></summary>

- **Smart model routing (you turn it on):** pick a light model for easy work (your free, offline on-device Qwen) and a strong one for hard work, in Settings > Models > Smart model. ATOM reads each request up front and sends it to the right one — a quick alarm, a weather question or reading your messages goes to the light model; coding, sending a message or email, payments, deleting things, or anything big and multi-step goes to the strong one. It stays off until you switch it on.
- **A personal home:** the welcome screen is no longer a fixed list. It builds its suggestions from your own phone — your most-used app, the chat you were last in, the time of day — and never suggests an app you don't have or a task you never do.

</details>

<details>
<summary><b>Earlier: 4.0.10</b></summary>

- **ATOM checks its own work:** after each tap, scroll or swipe, ATOM checks the screen really changed. If a tap does nothing, it quietly tries another way, and it only says "done" when something actually happened. At the end it checks the result matches what you asked and says Verified, Not verified or Failed.
- **Every task ends with an answer:** ATOM always tells you how a task went. If it is stopped or cannot finish, it says what it did and what it could not confirm, instead of going silent.
- **It stops on the impossible:** on a request a phone cannot do, ATOM takes stock as it goes and stops with a plain reason, instead of trying forever.
- **See where ATOM taps:** a small light moves to each button just before ATOM taps it, so you can follow along.
- **Evener look:** buttons and cards share one size across the app, so screens line up neatly.
- **The right chat opens:** when ATOM needs you or finishes in the background, tapping the notification opens the conversation it is about, not the last screen you were on.
- **"What was my last notification" just works:** ATOM reads all your notifications when you don't name an app, instead of giving up.

</details>

<details>
<summary><b>Earlier: 4.0.9</b></summary>

- **A light that moves:** while ATOM listens, bright comets race round the screen edge and a ripple comes in with every word you say.
- **Frosted glass:** the "Hey ATOM" panel is the same frosted glass as the app, blurring whatever is behind it (Android 12 and later).
- **The chat stays:** after the answer the panel stays open with your conversation and the type bar, so you can keep going. Back, a swipe down, a tap outside or the X closes it. Closing never stops a task that is running.
- Release titles now say ATOM.

</details>

<details>
<summary><b>Earlier: 4.0.8</b></summary>

- **"Hey ATOM" on screen:** say "Hey ATOM" and a silver-blue light glows around the screen, your words appear as you speak, and ATOM does the task right there. No guessing after the chime.
- **It sees what you see:** a "Hey ATOM" command can use what is on the screen, so "summarise this" or "reply to this" just works. It is skipped for password fields and secure screens, and one tap turns it off.
- **Type instead:** the panel has a "Type to ATOM" bar. Tap it to stop listening and type, fix a misheard command, or send a follow-up after the answer.
- **One light everywhere:** "Hey ATOM", the assistant and phone control share the same silver-blue glow.
- **Deep Think finishes its answers:** thinking models get far more room (up to 64K tokens for Claude, GPT and Gemini, more when the provider says so). If an answer still runs out, ATOM asks for the answer straight away and offers Continue.
- **Limits follow your model:** large models get more of the conversation, more screenshots and longer tool results; small ones stay light. Power users can tune them in Settings > LLM providers > Advanced.
- The notification shows the ATOM octopus and the name "ATOM".

</details>

<details>
<summary><b>Earlier: 4.0.7</b></summary>

- **"Hey ATOM" works again:** the wake-word models load and listen. In 4.0.6 they failed to start with a "Node number 2 (CONV_2D) failed to prepare" error.
- **Tiny offline models answer cleanly:** Qwen3 0.6B and other very small models get a short prompt and only the tools a request needs, so "set an alarm for 8:00" sets the alarm instead of printing fragments and stray `</think>` text. When a tiny model can't do a task, ATOM says so and suggests a larger one.

</details>

<details>
<summary><b>Earlier: 4.0.6</b></summary>

- **Report a problem:** one tap builds a report on the phone, with keys, tokens and personal data removed. You read it and share it yourself.
- **Ready-made routines:** Morning brief, Price watch, Weekly phone cleanup and Evening wrap-up. Pick one and tap Save.
- **Make me a website:** ATOM writes the page and opens a live preview that reloads as it edits. Each site has its own private address that only ATOM can open.
- **One-tap add key:** tap "add key" on the home screen to go straight to that provider's key screen.
- **"Allow all commands for this task" works:** terminal and shell commands show the whole command and offer it, so one tap covers the rest of the task.
- **A closer bubble menu:** hold the bubble and its three buttons sit right next to it.
- Thinking models such as DeepSeek and Kimi keep working with earlier tool steps after the app restarts.

</details>

<details>
<summary><b>Earlier: 4.0.5</b></summary>

- A frosted side menu.
- Longer tasks: runs keep going while they make progress, and **Continue** picks up a run that reached its step limit.
- One approval per task for shell commands.
- Offline model fixes: prompts that fit small context windows, and no more runaway output.
- Better built-in search: DuckDuckGo Lite, Bing and Mojeek before it gives up, then the agent browser.
- Keeps working with the screen off. Screen tasks wait for you to unlock.

</details>

## Install in 3 steps

1. **Get it.** Download `atom-<version>.apk` from **[Releases](https://github.com/namanwtf/atom/releases/latest)**, or add ATOM to **[Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/namanwtf/atom)** so it picks up new releases for you.
2. **Add a model.** Open ATOM and paste an API key, sign in with a subscription, or download an on-device model.
3. **Let it act (optional).** Turn on ATOM's accessibility service so it can operate apps, and switch on the floating bubble.

Updates also arrive inside the app (**Settings → About → Check for updates**). Each one is checked against its published SHA-256 and ATOM's signing certificate before it installs. ATOM isn't on Google Play, on purpose; an IzzyOnDroid listing is planned.

<details>
<summary><b>Permissions</b></summary>
<br>

ATOM asks for each permission the first time a feature needs it, and works without the optional ones. The full list, with what uses each one and when it's asked, is in [docs/PERMISSIONS.md](docs/PERMISSIONS.md).

| Feature | What it needs |
|---|---|
| Chat, memory, skills, MCP, subagents, schedules, terminal, Linux, web | Nothing beyond the app |
| Operating apps, reading the screen | Accessibility service |
| Floating bubble and run capsule | Display over other apps |
| Personal context (messages, calendar, location…) | That source's own Android permission, asked on first use |
| Deeper device control (freeze apps, system settings, logs) | Root (Magisk, KernelSU, APatch) or Shizuku |
| Hidden-screen tasks, system assistant extras | Root or the LSPosed module |

</details>

<details>
<summary><b>FAQ</b></summary>
<br>

**Do I need root?** No. Root, Shizuku or LSPosed only add extras, such as freezing apps or running tasks on a hidden screen.

**Does it cost anything?** ATOM is free. You pay your model provider, use a subscription you already have, or run a free on-device model.

**Will it drain my battery?** ATOM works only when you give it something to do. Schedules wake it briefly, and animations stop when it's idle.

**Why isn't it on Google Play?** That's deliberate. ATOM ships from here: GitHub Releases, the in-app updater and Obtainium, with IzzyOnDroid planned.

**Where does my data go?** See [Private by design](#private-by-design).

</details>

<details>
<summary><b>Building and contributing</b></summary>
<br>

ATOM is built and tested only on GitHub's runners. Every pull request runs the unit tests, builds the app and takes screenshots on an Android emulator, so you can see your change running without a phone (see [`.github/workflows`](.github/workflows)). Please use CI rather than building on a personal machine.

Issues and pull requests are welcome. More docs: [IMPORT.md](docs/IMPORT.md) (moving from an earlier install), [UPDATES.md](docs/UPDATES.md) (releases and in-app updates), [TESTING.md](docs/TESTING.md) and [PARITY_SPEC.md](docs/PARITY_SPEC.md) (the full feature checklist).

</details>

## License and credits

ATOM is free software under the [GNU General Public License v3.0 or later](LICENSE). The license grants no rights to the "ATOM" name or logo (GPL-3.0 §7(e)): modified versions must use their own name and branding. See [NOTICE](NOTICE).

Built on great open-source work, including llama.cpp/ggml, LiteRT-LM, OkHttp, Kotlin and kotlinx, Jetpack Compose, Miuix, Haze, Shizuku, PRoot, the Inter, Cormorant Garamond, Roboto Mono and JetBrains Mono fonts, and Lobe Icons. The full list, with licences, is in [NOTICE](NOTICE).

<p align="center"><br><img src="docs/assets/atom-mark.png" width="52" alt=""><br><sub>If ATOM saves you a few taps, a star helps other people find it.</sub></p>
