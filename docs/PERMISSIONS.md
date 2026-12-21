# Permissions

Atom declares 44 permissions (down from 54). Nothing is asked at first launch or on the setup screen. Each runtime
permission and special access is asked once, at the moment a feature or agent tool first needs it, with one sentence
saying why. If you say no, that feature is turned off and says so; Atom does not ask again (you can still allow it on
the Permissions page any time).

How the asking works: a tool that lacks a permission returns "needs X, ask the user" to the agent and queues one
in-context prompt (`atom.ui.permission.PermissionAsks`, shown by `PermissionAskHost`). The answer is remembered per
permission, so the same prompt never comes back in a loop.

## Simple start

ATOM has to work for a child on their first day and for an expert every day. The rules:

- **No setup wall.** ATOM opens straight on the chat. Nothing is asked at launch.
- **One choice on a fresh install.** Until something can answer, the empty chat shows a single card, "First, choose
  how ATOM thinks", with two buttons: **On this phone** (free, private, works offline, a one-time download) and
  **Online AI**, which opens the selected provider's key or sign-in screen. The suggestion chips wait until a model
  works, because tapping them before that only shows an error.
- **"On this phone" is one tap.** It gets the on-device pack (loaded inside ATOM, so Android shows no install screen),
  downloads the model that suits the phone (Gemma 4 E2B from 6 GB of RAM, Qwen3 0.6B below), and makes it the one
  ATOM uses. The card shows one line, "Getting ATOM ready on this phone… 46%", and the examples appear when it is
  done. On mobile data with more than 200 MB to fetch it asks first: **Use mobile data** or **Wait for Wi-Fi**. With
  no internet or too little free space (the download plus 500 MB) it says so in one sentence, with **Try again**.
  **More choices** under the card opens the full on-device screen for anyone who wants to pick a model. The
  decisions are in `QuickStartPlan` and unit-tested.
- **Examples, not instructions.** Once a model works, the empty chat shows three things to try ("Set an alarm for
  7 am", "Call Mom", "What's the weather today?") above the suggestion chips.
- **Asked when needed.** Each permission is asked the first time a feature needs it, with one sentence saying why
  (see below).
- **"Make ATOM do more"** (formerly Permissions & setup) is an optional checklist. "How ATOM thinks" comes first
  while nothing is chosen, then tapping in other apps, voice, offline use, notifications and battery. Shell access
  is marked "For experts" and comes last.
- **Plain words on screen.** Words like "PSI" or "CPU wake lock" stay in the prompts ATOM sends and in Advanced,
  not on the screens a new user sees.
- **Screenshots always work.** ATOM never marks its own windows as secure (`FLAG_SECURE`), so you can screenshot
  any ATOM screen. It only reads that flag on other apps' windows, to stay out of them.

The Permissions page has two groups: **Needed for core features** (accessibility, floating window) and
**Optional — asked only when used** (everything else).

## Needed for core features

| Permission | Kind | Used by | When it is asked |
| --- | --- | --- | --- |
| Accessibility service (Atom Agent) | Special access | Reading the screen, taps, swipes, typing, screenshots for tasks you start | Setup screen and Permissions page show a button; you switch it on in system settings |
| `SYSTEM_ALERT_WINDOW` | Special access | Floating bubble, run capsule, assistant overlay | Permissions page or when you turn on the bubble/overlay |

## Runtime permissions (asked only when used)

| Permission | Used by | When it is asked |
| --- | --- | --- |
| `POST_NOTIFICATIONS` | Running-task notification with Stop, background results, scheduled task results, download and install progress | The first time a task is still running after a few seconds, or you turn on a scheduled task or automation that reports, start a model download or a Linux install |
| `RECORD_AUDIO` | Voice input, audio chat, "Hey Atom" | When you tap the mic, open audio chat or switch on "Hey Atom" |
| `CAMERA` | Live's camera view: your model sees what the back camera sees, only while that view is open | The first time you tap Show the camera in Live |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | `time_and_location` tool; place and Wi-Fi-name automations | When the agent first needs your location (not for time-only questions), or when you add a place trigger |
| `ACCESS_BACKGROUND_LOCATION` | Place automations that fire while Atom is closed | Only from the automation editor, after foreground location, when a rule uses a place trigger |
| `READ_CONTACTS` | `contacts_search`, contact names in SMS and call searches | When the agent first looks up a person |
| `READ_SMS` | `sms_verification_code`, `sms_search` | When the agent first reads a code or searches messages |
| `READ_CALL_LOG` | `call_log_search` | When the agent first searches your calls |
| `CALL_PHONE` | `phone_call` starts the call itself (without it, the dial pad opens with the number and ATOM taps Call) | After the first call you ask for, shown once when you are back in ATOM |
| `READ_CALENDAR`, `WRITE_CALENDAR` | Calendar search, read, create, update, delete | When the agent first reads or changes the calendar (one system prompt for both) |
| `BLUETOOTH_CONNECT` | Bluetooth device automations | From the automation editor, when a rule uses a Bluetooth trigger |
| `ACCESS_LOCAL_NETWORK` | Models, MCP servers, browser and terminals on your LAN (Android releases that gate local network access) | Permissions page; internet access never needs it |
| Health Connect reads: `health.READ_STEPS`, `READ_DISTANCE`, `READ_TOTAL_CALORIES_BURNED`, `READ_EXERCISE`, `READ_SLEEP`, `READ_HEART_RATE`, `READ_RESTING_HEART_RATE`, `READ_WEIGHT` | `health_summary` (exactly these types, nothing else) | Through Health Connect when you ask a health question, only for that topic (activity, sleep, heart or weight) |

## Special access (switched on in system settings, asked only when used)

| Permission | Used by | When it is asked |
| --- | --- | --- |
| `MANAGE_EXTERNAL_STORAGE` (All files access) | `files_search` for photos, videos, music, recordings, documents and downloads; Linux and the terminal seeing `/sdcard` | When the agent first searches shared files (it shows Atom's own files until then), or from the Workspace page. The app's own image and file pickers use the system Photo Picker and document picker, which need no permission |
| `PACKAGE_USAGE_STATS` (Usage access) | `app_usage`, per-app storage ranking | When the agent first needs screen time or app storage |
| Notification access (listener service) | Current notifications, 7-day history, messenger triage, notification automations | When the agent first reads notifications, or from the automation editor |
| `WRITE_SETTINGS` | Brightness, screen timeout, auto-rotate without root | Permissions page |
| `WRITE_SECURE_SETTINGS` | Switches phone control (the accessibility service) back on after Android turned it off, only if you had it on before | Never asked: granted once over Shizuku or root, the first time ATOM restores phone control that way |
| `ACCESS_NOTIFICATION_POLICY` | Lists Atom on the Do Not Disturb access page (silent/vibrate/DND without root) | Permissions page |
| `SCHEDULE_EXACT_ALARM` | Scheduled tasks and timed automations start on the minute | Scheduled tasks health banner and the automation editor, when you tap it |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Background runs not cut off by Doze | Only from the Scheduled tasks health banner, when you tap it. The Permissions page opens the battery list instead |
| `REQUEST_INSTALL_PACKAGES` | In-app update | Only when you tap Install on an update |
| `ACCESS_MOCK_LOCATION` | Optional GPS spoofing | Only if you pick Atom as the mock location app in Developer options |

## Install-time (never prompted)

| Permission | Used by |
| --- | --- |
| `INTERNET` | Cloud models, web search, browser, downloads |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Network status, Wi-Fi state, Wi-Fi automations |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Running agent tasks, automation trigger listener, terminal sessions, location spoofing (each only while active) |
| `FOREGROUND_SERVICE_DATA_SYNC` | Model downloads and the Linux install (WorkManager foreground workers) |
| `FOREGROUND_SERVICE_MICROPHONE` | "Hey Atom" listening, only while switched on |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Read aloud |
| `POST_PROMOTED_NOTIFICATIONS` | Android 16+ Live Update for the running task |
| `WAKE_LOCK` | Keeping the CPU awake during a run and read aloud |
| `VIBRATE` | The "Hey Atom" wake tick |
| `RECEIVE_BOOT_COMPLETED` | Re-arming scheduled tasks; re-applying saved firewall rules or charge limits (receiver off until you save one) |
| `QUERY_ALL_PACKAGES` | Finding any installed app by name (sideloaded build) |
| `com.android.alarm.permission.SET_ALARM` | Setting alarms and timers in the clock app |

## Removed in this change

| Permission | Why |
| --- | --- |
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_AUDIO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE` | Duplicates: shared-file search already used All files access for documents and downloads, and that one grant covers media too. The app's own UI uses the Photo Picker and document picker |
| `health.READ_HEIGHT`, `health.READ_BODY_FAT` | Dropped from `health_summary`; the manifest now lists exactly the types it reads |
| `NEARBY_WIFI_DEVICES` | No code used it (no Wi-Fi scanning, Aware or P2P); LAN access is `ACCESS_LOCAL_NETWORK` |
| `CHANGE_WIFI_STATE` | No code used it: Wi-Fi is toggled through Shizuku/root or the system panel |
| `NFC` | No code used it: reading whether NFC is on needs no permission, toggling goes through Shizuku/root or the panel |
| `MODIFY_AUDIO_SETTINGS` | No code used it: volume and ringer changes do not need it |
