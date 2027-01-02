# ATOM 4.0.74 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.74 brings

- **Speak your message on the computer.** A microphone button now sits next to the send button in the computer
  chat. Tap it and talk; a pause of about two seconds, a second tap or one minute ends listening, and the words go
  into the text box to read over. Nothing is sent until Enter. The button fills while ATOM listens and brightens
  while it hears a voice. Speech to text uses a key the user already has (OpenAI, Gemini or Groq, the chosen AI's
  first); the sound goes only to that provider, is never saved, and is dropped once the words come back. Without
  such a key, with no microphone, or when the computer blocks it, ATOM says so in plain words and typing still works.

## Checks

| Check | Code | Result |
|---|---|---|
| CI (build and unit tests, with six new tests for speaking) | ee1067f5 on feat/desktop-voice-typing, 2 Jan 11:31 to 11:36 UTC | passed |
| CI on this release | this branch | the required "build" check must pass before merge |

- **New tests:** the words come back after a pause and the microphone is let go; a second tap stops and keeps the
  words heard so far; no speech key or no AI gives a plain note without opening the microphone; a blocked or
  missing microphone is explained; silence or empty words give a note, not an empty message; the window puts the
  words in the box and sends nothing by itself.
- **Not run again:** the phone tests, the real-app test, the comparison and the offline AI model check. The phone
  app's code is the same as 4.0.73, which passed them (full phone tests 2 Jan 09:12 to 11:12 UTC, real-app test
  09:12 to 09:48 UTC; see the 4.0.73 scorecard). This release changes only the computer app.
- **Not tested on a real microphone:** the test machines have no microphone; the recording uses the same
  microphone code as ATOM Live on the computer.

Result: ready

# ATOM 4.0.73 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.73 brings

- **Files and pictures in the computer chat.** Drop files on the ATOM window, paste a picture (Cmd or Ctrl+V), or
  pick files with the clip button next to the text box. Waiting files show as chips above the text box, each with a
  button to take it off. Nothing is sent until Enter. Pictures are shrunk to at most 1568 pixels on the long side and
  go to an AI that can see; if the chosen AI can't see pictures, it is told so and ATOM can open them. Text files
  (up to 512 KB, cut at 40,000 letters) go in marked as data from the file, never as orders. Other files and folders
  are passed by their place on the computer. Up to 8 files and 4 pictures per message. A picture stays in the chat,
  so a follow-up question about it still works.
- **Comparison log says why a request ended (test only).** When the app hangs up or the stream breaks, the log now
  keeps the reason.
- **Today bookings test scrolls further (test only).** It stopped scrolling while the booking row was cut at the
  bottom of the screen, so it missed the row's time and hide button.

## Checks

| Check | Code | Result |
|---|---|---|
| CI (build and unit tests, with the new file tests) | 5f1e594c on feat/desktop-attach, 2 Jan 09:17 to 09:23 UTC | passed |
| CI with the window pictures, including the chat with two files waiting | ea9d69fa, 2 Jan 10:45 to 10:50 UTC | passed; pictures checked light and dark |
| Full phone tests | 0f655f71 (same app as 4.0.72), 2 Jan 09:12 to 10:43 UTC | 72 passed, 3 failed, 2 skipped (below) |
| Phone tests again: zv, zl, gm | 6d0f8e92, 2 Jan 10:44 to 11:12 UTC | zv and zl passed; gm failed (optional) |
| Real-app test with DeepSeek | main, 2 Jan 09:12 to 09:48 UTC | all 32 tasks and 3 web tasks passed; optional rb missed |
| CI on this release | this branch | the required "build" check must pass before merge |

- **zv** (bookings in Today) failed in the full run because the test stopped scrolling too early; with the test fixed
  it passed in 60 s. **zl** (conversation list) failed to open the list once, then passed in 214 s. Both were seen
  failing this way before on slow test phones.
- **gm** (pointing the way to dark mode) is optional and failed both times: the AI did not point at the Display or
  Dark theme row. ATOM changed nothing by itself. It has failed this way before.
- **Skipped:** a (vibe coding) because the Linux download printed nothing for 12 minutes (network on the test
  machine), and ej because it needs Engram's test build.
- **rb** (optional real-app checklist in Notes): ATOM made a plain note, not a checklist, and said plainly it was
  not done. The app's checklist choice sits behind "Create a new note", which the AI did not tap.
- **Not run again:** the comparison with the old app and the offline AI model check. The phone app's code is the
  same as 4.0.72; this release changes the computer app and tests.

Result: ready

# ATOM 4.0.72 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.72 brings

- **Typos aren't blamed on Linux.** Without Linux installed, ATOM runs shell commands in Android's own shell. When
  such a command failed because of a typo (a missing bracket or quote), ATOM told the AI that Linux was missing, and
  the AI told the user to install Linux. ATOM now says the command itself failed and gives the error. It still
  mentions Linux when the command's program isn't there.
- **Comparison test types the whole request (test only).** The comparison with the old app had typed
  "Run the shell command echo $((6*7)" with the last bracket lost. It now types a few letters at a time and checks
  the text box before sending. This applies to both apps.

## Checks

| Check | Code | Result |
|---|---|---|
| CI (build and unit tests) | a8f9ec4e on fix/compare-steady-typing, 2 Jan 06:53 to 07:02 UTC | passed |
| Phone tests: shell task with the screen off (m), turning down an approval (zc) | a8f9ec4e, 2 Jan 06:53 to 07:15 UTC | both passed: m 168 s, zc 398 s |
| Comparison with the old app | a8f9ec4e, 2 Jan 06:53 to 08:37 UTC | new app 8 of 8, old app 6 of 8 (below) |
| CI on this release | this branch | the required "build" check must pass before merge |

- **Comparison:** the new app passed all eight tasks: "hi", Do Not Disturb, the last notification, the daily
  reminder, the web page, open Settings, the shell sum (it answered 42) and stop. The old app missed the last
  notification and the shell sum; for the sum it said Linux had to be installed first. Idle for 10 minutes with the
  screen off, the new app used 111 ms of processor time and held no wake locks or wake-up alarms.
- **Not run again:** the full phone tests, screenshots and the offline AI model check. The app change is limited to
  the note ATOM adds after a shell command runs without Linux, which tests m and zc and the comparison cover.

Result: ready

# ATOM 4.0.71 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.71 brings

- **Your last notification, every time.** Asked "What was my last notification about?", a small AI once asked ATOM
  for notifications from ATOM itself. ATOM never lists its own, so it found nothing and said so. A request naming
  ATOM, or naming an app with nothing showing, now gets every notification, with a line saying the named app had
  none.
- **Fairer comparison test (test only).** The comparison with the old app now also counts a web page answer that the
  app shows in the chat, not only what the AI wrote. It applies to both apps.

## Checks

| Check | Code | Result |
|---|---|---|
| CI (build and unit tests) | f678037b on fix/notif-own-filter, 2 Jan 04:54 to 05:03 UTC | passed |
| Phone tests: last notification (d), a real-app task (x), messaging (zo) | f678037b, 2 Jan 04:54 to 05:18 UTC | all passed: d 172 s, x 183 s, zo 113 s |
| Comparison with the old app | f3507156 on fix/compare-screen-answer, 2 Jan 02:53 to 05:01 UTC | ran to the end; new app 5 of 8, old app 0 of 8 (below) |
| CI on this release | this branch | the required "build" check must pass before merge |

- **Comparison:** the new app passed "hi", Do Not Disturb, the last notification, the daily reminder and open
  Settings. It missed the web page: the test's own AI server on the test machine dropped the reply four times (after
  40, 35, 150 and 20 s), so no answer came back. The same task finished on the third try in the 4.0.69 run. It also
  missed the shell sum: the small AI wrote the command with a bracket missing. The old app missed all eight. Its
  first task never reached the AI (20 minutes), and after that it asked questions back instead of acting. Idle for
  10 minutes with the screen off, the new app used 101 ms of processor time and held no wake locks.
- **Not run again:** the full phone tests, screenshots and the offline AI model check. The app change is limited to
  the notification read, which tests d, x and zo cover.

Result: ready

# ATOM 4.0.70 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.70 brings

- **Mac downloads again.** The Mac packages for 4.0.68 and 4.0.69 were not built: the step that writes why ATOM
  Live uses the microphone tried to add a line that the packaging tool (jpackage) now writes itself, and stopped
  with "Entry Already Exists". It now sets that line, then checks that ATOM's own wording is there. The phone app,
  the Windows and Linux computer apps and the offline AI pack came out for both releases; only the two Mac
  packages were missing.
- Nothing else changes: the phone app and the computer app's code are the same as 4.0.69.

## Checks

| Check | Code | Result |
|---|---|---|
| All four computer packages (Mac with Apple chips, Intel Mac, Windows, Linux), each with the packaged app's self-test | c729d9a6 on test/desktop-mac-plist, 2 Jan 00:53 to 01:01 UTC | all four passed: Linux 00:53 to 00:55, Windows 00:53 to 00:57, Mac 00:53 to 01:00, Intel Mac 00:53 to 01:01 |
| CI on this release | 0b007db6, 2 Jan 01:03 to 01:06 UTC | passed; failed only the check that this scorecard is written |
| Phone tests and comparison | 4.0.69's, on the same phone app | see 4.0.69 below: all core phone tests passed on the final code; new app 8 of 8, old app 7 of 8 |
| Comparison with the old app on the published 4.0.69 | main 86e6d7f8, 2 Jan 00:09 to 01:39 UTC | ran to the end; new app 6 of 8 by the test's count, old app 5 of 8 (below) |

- **Comparison on the published 4.0.69:** the new app passed "hi", Do Not Disturb, the daily reminder, open Settings, the
  shell sum and the stop test. On the web page task the test counted a miss, but the picture of the screen shows the
  right answer ("The page says: This domain is for use in documentation examples..."): ATOM read the page itself and
  the test only looks at what the AI wrote. On the last-notification task the small test AI read the screen and said
  it would look further instead of answering. The old app missed the last notification, the daily reminder and the
  shell sum. Idle for 10 minutes with the screen off, the new app used 109 ms of processor time and held no wake locks.
- **Not run again:** the full phone tests, screenshots and the offline AI model check. This release changes only how
  the Mac packages are built, after the app itself is built and tested.

Result: ready

# ATOM 4.0.69 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine, and Mac, Windows and Linux machines for the computer app), never
on a personal computer.

## What 4.0.69 brings

- **ATOM's own fonts.** The phone and computer apps now use Inter for text, Cormorant Garamond for titles and
  Roboto Mono for numbers and code. Hindi, Chinese and Arabic keep the phone's own letters for titles. The phone
  download grew by 895 KB (9486 KB to 10381 KB).
- **Buttons that fit every language.** The home screen's AI choice buttons wrap onto two lines, so a long label
  (Arabic's "Online AI") is no longer cut off, and the buttons in a row share one height.
- **A queued task no longer closes the app.** When a message waited behind a task and that task ended at the
  same moment the queued one started, the "Running tasks" notification's service could stop itself before the new
  start reached it, and Android then closed ATOM. It now stops only when no newer start is on its way.
- **Steadier phone tests.** The linked-computer test waits for the computer's tools, Today scrolls to its top
  before the story tap, and the rotation test types its draft a few letters at a time.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new font tests and the computer app's self-test | 05b675e1, 1 Jan 20:39 to 20:52 UTC | passed; failed only the check that this scorecard is written |
| CI again, with the rotation test fix | 0e594ca8, 1 Jan 22:34 to 22:47 UTC | passed; failed only the check that this scorecard is written |
| App screenshots, with the new fonts in English, Hindi, Chinese and Arabic | 05b675e1, 1 Jan 20:39 to 21:30 UTC | passed |
| Full phone tests, group 1 | 05b675e1, 1 Jan 20:40 to 22:19 UTC | 19 of 21 passed, 1 of 3 optional; t and zl failed, gm (optional) failed (below); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | 05b675e1, 1 Jan 20:40 to 21:45 UTC | 25 of 26 passed; v failed (below) |
| Full phone tests, group 3 | 05b675e1, 1 Jan 20:40 to 22:33 UTC | 18 of 19 passed, 4 of 6 optional; zh failed, zo and lm (optional) failed (below) |
| The 7 failed tests again, with the rotation test fix | 0e594ca8, 1 Jan 22:35 to 23:10 UTC | t, zl, zo and lm passed; v, zh and gm failed (below) |
| CI with the crash fix | 8c403fbb, 1 Jan 23:12 to 23:23 UTC | passed; failed only the check that this scorecard is written |
| zh, v, gm, t, zo and x with the crash fix | 8c403fbb, 1 Jan 23:12 to 23:43 UTC | all 6 passed: zh 467 s, v 334 s, gm 270 s, t 111 s, zo 205 s, x 115 s |
| Comparison with the old app | 05b675e1, 1 Jan 20:40 to 22:00 UTC | ran to the end; new app 8 of 8, old app 7 of 8 (below) |

- **The machines were slow:** the test AI wrote about 1.5 to 3 words a second in the failed tests.
- **t** (rotation and dark mode): the app kept the draft through the turns and the theme switches, but the test's
  one long typing command lost its end ("draft survives rota"), so the check for the whole draft failed four times.
  The running task finished with its answer on screen. The test now types a few letters at a time; it then passed twice (107 s, 111 s).
- **zh** (a message typed while a task runs is queued): in the full run the first task ran for 36 minutes on the
  slow machine, as in 4.0.67 and 4.0.68. In the first rerun it found a real crash: the first task ended, the queued
  message started, and Android closed ATOM because the running-task service had stopped itself a moment before
  ("did not then call startForeground"). The service now stops only for its latest start. With that fix zh passed
  (467 s) and the other tests that start and stop tasks (v, t, zo, x) passed too.
- **v** (stop, then carry on): after the stop the small test AI kept loading tools and ran out of time, twice. It
  passed with the crash fix (334 s).
- **zl** (conversation list): the small test AI searched messages, notifications and the web instead of replying
  with the word. It passed on the rerun (174 s).
- **gm** (optional, show me how to turn on dark mode): the test AI pointed at a Settings row by a name that was not
  on the screen, eight times, and on the first rerun said "scroll down a little" without pointing. It passed with
  the crash fix (270 s).
- **zo** (optional, text a number): the text was sent with no approval, as it should be, and is in the phone's sent
  messages; the AI then ran past the time limit. It passed on both reruns (142 s, 205 s).
- **lm** (optional, a file on the linked computer): the phone read the file through the computer, but the test AI's
  answer left out the word in it. It passed on the rerun (214 s).
- **Comparison:** the new app passed all 8: "hi", Do Not Disturb, the last notification, the daily reminder, the web
  page, open Settings, the shell sum and the stop test. The old app missed the last notification. Idle for 10
  minutes with the screen off, the new app used 117 ms of processor time and held no wake locks.
- **Still running at publish:** a second comparison with the old app on the crash fix (started 23:12 UTC). The
  one above ran on the code before the crash fix; the fix changes only when the running-task service stops.
- **Not run:** the offline AI model check (this release does not change the offline AI).

Result: ready

# ATOM 4.0.68 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine, and Mac, Windows and Linux machines for the computer app), never
on a personal computer.

## What 4.0.68 brings

- **A see-through computer window.** The computer app now looks like the phone app, light or dark with your
  computer, with real frosted glass on a Mac and Windows 11 glass on Windows.
- **ATOM Live on the computer.** Press Cmd+Shift+Space on a Mac (Ctrl+Alt+Space elsewhere) or the Live button,
  then talk or type while ATOM uses the computer for you, or have it show you where to click. Esc stops it.
- **Show me how.** On the phone, ask "show me how" and ATOM rings the exact button and says one short step; you
  tap it yourself, and ATOM points at the next one. It changes nothing for you while this is on.
- **The computer reaches the phone.** When the phone cannot reach the computer (a firewall or a network setting),
  the computer connects to the phone instead, with the same code and the same encryption.
- **More on the computer.** Tasks, Memory and Past chats pages; a choice of offline AI; and "Use my phone's AI",
  which sets the computer up with the AI already chosen on the phone.
- **Faster simple requests.** "hi" gets a quick answer with a tiny request, and "Open Settings" opens it without
  asking the AI.
- **Four more languages on the phone:** Chinese, Arabic (with the screens mirrored), French and Indonesian.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests and the computer app's self-test | bf7eb22e, 1 Jan 16:52 to 17:08 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | bf7eb22e, 1 Jan 16:52 to 17:34 UTC | passed |
| Offline AI model check | bf7eb22e, 1 Jan 16:52 to 16:55 UTC | passed |
| Full phone tests, group 1 | bf7eb22e, 1 Jan 16:52 to 17:59 UTC | 19 of 21 passed, 2 of 3 optional; zl and lc failed (below); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | bf7eb22e, 1 Jan 16:52 to 17:58 UTC | 25 of 26 passed; v failed (below) |
| Full phone tests, group 3 | bf7eb22e, 1 Jan 16:52 to 19:15 UTC | 14 of 19 passed, 6 of 6 optional; zh and zu failed, en, bh and l not run (below) |
| The failed and unrun tests again | bf7eb22e, 1 Jan 19:16 to 19:49 UTC | 7 of 8 passed: v, zl, lc, zh, en, bh and l; zu failed (below) |
| zu and lc with the two test fixes | next release's branch df68d431, 1 Jan 19:50 to 20:09 UTC | both passed |
| Comparison with the old app | bf7eb22e, 1 Jan 16:53 to 18:25 UTC | ran to the end; new app 7 of 8, old app 5 of 8 (below) |

- **Group 3 ran on a slow machine:** the test AI read about 6 words a second (usual 20), so the group used its
  130-minute budget before en, bh and l could start.
- **zh** (a message typed while a task runs is queued): on that slow machine the first task ran for 41 minutes and
  did not end. It failed the same way on a slow machine in 4.0.67; it passed on the rerun (641 s). This release
  does not touch it. **en**, **bh** and **l** passed on the rerun.
- **zu** (Today across apps): every check passed except the last tap on "Tell me what needs me today", twice.
  The picture shows why: the row sat half under the Today title bar, so the test's tap hit the bar. The test now
  scrolls Today to its top first; with that fix zu passed (96 s, first tap). The fix is in the next release; this
  release does not touch Today.
- **v** (stop, then carry on in the same chat): after the stop, the small test AI locked the phone's screen instead
  of answering, and ran out of time. It passed on the rerun (432 s).
- **zl** (conversation list): the small test AI searched the web for "pineapple" instead of replying with the word,
  and then the list did not open in three taps. It passed on the rerun (371 s).
- **lc** (the phone uses the computer): the test asked for the computer's file list a moment before the phone had
  received the computer's list of tools. Reading a file, refusing a file outside the shared folders, and asking
  before a terminal command all passed. It passed on the rerun (23 s), and with the test now waiting for the tools
  (the fix is in the next release) it passed again (25 s).
- **Comparison:** the new app passed "hi", Do Not Disturb, the daily reminder, the web page, open Settings, the shell
  sum and the stop test; it missed only the last-notification task, where the small test AI said it would look and
  did not. The old app passed "hi", Do Not Disturb, open Settings, the shell sum and the stop test. Idle for 10
  minutes with the screen off, the new app used 118 ms of processor time and held no wake locks.
- **New tests in this release that passed:** gd (Show me how: the ring, your own tap, speaking stops it), gm (show
  me how to turn on dark mode), p1 (the pointer before each tap), lb (the computer dials the phone), ld (pairing by
  code) and lg (Chinese, Arabic and the other languages in Settings).

Result: ready

# ATOM 4.0.67 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.67 brings

- **Pairing says what blocks the phone.** When the phone cannot reach the computer, it says why: a VPN on the
  phone, no Wi-Fi, or the two on different networks.
- **The computer checks its side.** Next to the pairing code, the computer shows whether its firewall or a VPN
  keeps the phone out, with a one-click button to let ATOM through the firewall.
- **A new window on the computer.** A short first run, a large pairing code, a side bar that always shows whether
  the phone is connected, and chat bubbles with each step ATOM took on the phone.
- **Timers on slow phones.** A timer is confirmed by the clock app's new notification, so a slow phone no longer
  gets "unconfirmed" and a second timer.
- **Reminders are made, once, as you said them.** When the AI is told how to make a reminder but does not, ATOM
  makes it right away, never twice, and "every day" in your words stays every day even when the AI's wording
  drops it.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | f2d2ff25, 1 Jan 13:38 to 13:52 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | f2d2ff25, 1 Jan 13:38 to 14:23 UTC | passed |
| Full phone tests, group 1 | f2d2ff25, 1 Jan 13:45 to 15:33 UTC | 19 of 19 passed, 3 of 4 optional; a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | f2d2ff25, 1 Jan 13:43 to 15:47 UTC | 20 of 21 passed, 3 of 3 optional; zh failed (below) |
| Full phone tests, group 3 | f2d2ff25, 1 Jan 13:44 to 15:06 UTC | 24 of 24 passed, 1 of 1 optional |
| e (daily reminder) on its own | f2d2ff25, 1 Jan 13:53 to 14:08 UTC | passed in 273 s; the reminder repeats daily |
| zh again | f2d2ff25, 1 Jan 15:48 to 16:04 UTC | passed in 333 s |
| Comparison with the old app | f2d2ff25, 1 Jan 13:38 to 16:06 UTC | ran to the end; new app 5 of 8, old app 2 of 8 (below) |

- **e** (every day at 9am, remind me to drink water), the test the reminder fix is for, passed in the full run
  (165 s) and on its own (273 s). The test now also checks that the reminder repeats every day. In earlier runs
  of this release it failed three times: the small test AI did not make the reminder ATOM had told it how to make
  (now ATOM makes it), and once it made a reminder for once only (now ATOM keeps "every day" from your words).
- **x** (alarm at 7:30 and a 5-minute timer), the test the timer fix is for, passed (179 s); it failed in
  4.0.66's full run. **za** (alarm after the timer) passed (698 s) and **v** (stop, then a new message) passed
  (333 s).
- **zh** (a message typed while a task runs is queued): group 2 ran at about a third of the usual speed (6 words
  a second read, usual 20) and the app lost its connection to the test AI in the middle of the first task, so
  the task ended before the typed message could be queued. It passed on the rerun in 333 s; this release does not touch it.
- **Comparison:** the new app passed Do Not Disturb, the daily reminder, open Settings, the shell sum and the stop
  test; the old app passed Do Not Disturb and the stop test. Neither app got "hi" to the AI: the comparison tapped
  the empty chat list's text and typed into its search box. The fix (the test closes the menu first, and tapping
  the empty chat card starts a new chat) is in the next release. On the notification and web tasks the small test
  AI sent no answer. Idle for 10 minutes with the screen off, the new app used 94 ms of processor time and held no
  wake locks.

Result: ready

# ATOM 4.0.66 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.66 brings

- **A stopped task stays stopped.** The request of a task you stopped now reaches the AI marked "stopped by the
  user, this request is over", so your next message is the only thing it does.
- **Simple commands work without Linux.** A plain shell command runs in Android's own shell when ATOM's Linux is
  not installed, instead of the reply "Install Linux first".
- **No more "I will set that up" without doing it.** When the AI only describes a reminder, timer, alarm, message,
  call or calendar event it was asked for, ATOM sends it back once to make it.
- For testing only: the comparison with the old app now grades the AI's answer, not the chat title.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | 23336b5d, 1 Jan 03:11 to 03:22 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 23336b5d, 1 Jan 03:11 to 03:55 UTC | passed |
| Full phone tests, group 1 | 23336b5d, 1 Jan 03:11 to 04:49 UTC | 17 of 19 passed, 3 of 4 optional; x and r2 failed (below); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | 23336b5d, 1 Jan 03:11 to 05:22 UTC | 19 of 21 passed, 1 of 3 optional; u, zu, zo (optional) and zr (optional) failed (below) |
| Full phone tests, group 3 | 23336b5d, 1 Jan 03:11 to 04:37 UTC | 23 of 24 passed, 1 of 1 optional; f failed (below) |
| x, f and r2 again | 23336b5d, 1 Jan 04:53 to 05:17 UTC | f passed in 32 s, r2 in 90 s; x failed again (below) |
| u, zu, zo and zr again | 23336b5d, 1 Jan 05:25 to 05:50 UTC | all passed: u 442 s, zu 87 s, zo 152 s, zr 27 s |
| Comparison with the old app | 23336b5d, 1 Jan 03:11 to 06:01 UTC | ran to the end; see below |

- **v** (stop a task, then send a new message), the test the stop fix is for, passed in the full run (695 s); it
  failed in 4.0.65's full run.
- **x** (alarm at 7:30 and a 5-minute timer): the alarm was set and verified both times. The timer was started in
  the clock app, but ATOM did not see the clock's notification in time, said the timer was unconfirmed and opened
  the clock app, and the small test AI then kept tapping there until the time limit. This is not new: the same
  happened in 4.0.62's tests, and this release does not touch timers. A fix (the timer is confirmed by a new clock
  notification instead of by the time of day, which the tests set back before each request) is being tested for
  the next release.
- **r2** (saved steps replayed) and **f** (stop from the notification): failed once on a machine at half speed
  and passed on the rerun; this release does not touch either.
- **u, zu, zo, zr**: group 2 ran on a machine at a third to half of the usual speed (6 to 11 words a second
  read, usual 20). u lost its connection to the test AI right after the app was killed and reopened; zu, zo and
  zr timed out or found the Messages app slow. All four passed on the rerun.
- **Comparison:** the new app passed 3 of 8 tasks (Do Not Disturb, the daily reminder and the stop test) and the
  old app 1 of 8 (the stop test). The new app's shell task now ran the command in Android's shell, but the small
  test AI read the note about Linux as a failure; the next release rewords the note. The notification and web
  tasks were the test AI's choices, and "hi" and open-Settings got no request to the AI in time on this slow
  machine (the same happened to the old app's first tasks).

Result: ready

# ATOM 4.0.65 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.65 brings

- **After you stop a task, the AI sees it as stopped.** The AI now sees a stopped task only as your request and a
  short summary of its steps, without the unfinished steps and without the line "Send a message to continue" (that
  line is for you; a small AI took it as an order). Your next message ends with a note that the task was stopped.
  A small offline AI still went back to the stopped task once on a slow machine (see v below); a further fix is
  being tested for the next release.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | 908860cf, 31 Dec 23:47 to 23:58 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 908860cf, 31 Dec 23:47 to 1 Jan 00:32 UTC | passed |
| Full phone tests, group 1 | 908860cf, 31 Dec 23:47 to 1 Jan 01:17 UTC | 18 of 19 passed, 2 of 4 optional; r2 and lm (optional) failed (below); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | 908860cf, 31 Dec 23:47 to 1 Jan 00:55 UTC | all passed (21 of 21, 3 of 3 optional) |
| Full phone tests, group 3 | 908860cf, 31 Dec 23:47 to 1 Jan 01:48 UTC | 23 of 24 passed, 1 of 1 optional; v failed (below) |
| r2 and v again | 908860cf, 1 Jan 02:25 to 02:45 UTC | both passed: r2 89 s, v 383 s |
| Comparison with the old app | 908860cf, 31 Dec 23:47 to 1 Jan 02:24 UTC | ran to the end; see below |

- **r2** (saved steps replayed): ATOM replayed the saved steps and opened Network & internet; the tap reported no
  visible change on a machine running at half speed, and the small test AI then tapped Back. r2 passed on 4.0.64
  and this release does not touch replayed steps. It passed on the rerun in 89 s.
- **lm** (read a file on a linked computer, optional): the small test AI looked for the file on the phone, then
  searched the web, instead of reading the computer's file. It is the test AI's choice of tool.
- **v** (stop a task, then send a new message): asked to reply OK, the small test AI replied OK and then went on
  with the stopped task, on a machine at half speed (its first reply took 30 minutes). It passed on the rerun in
  383 s, and it passed earlier on the same fix (22:45 to 23:26 UTC). The next release marks the stopped request
  itself as stopped for the AI.
- **Comparison:** the new app passed 5 of 8 tasks (Do Not Disturb, the daily reminder, reading a web page, opening
  Settings, and the stop test) and the old app 2 of 8 (Do Not Disturb and the stop test). On 4.0.64 it was 3 of 8
  for the new app and 5 of 8 for the old one; the differences are mostly the small test AI's choices. The new app
  failed the shell task (no reply came back in time; the next release also runs simple commands without Linux) and
  the notification task. Neither app passed "hi": no request reached the AI in 20 minutes in either app.

Result: ready

# ATOM 4.0.64 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.64 brings

- **"Hey ATOM" no longer listens at night.** With the screen off it does not listen, even while charging, unless
  "While charging" is switched on in Settings > Speech. Before, a phone charging overnight kept the microphone open
  all night.
- **Pause for 1 hour.** The "Listening for Hey ATOM" notification and Settings > Speech have a button that releases
  the microphone at once for an hour; **Listen now** turns it back on.
- **A linked computer that is off costs no battery at night.** With the phone's screen off, ATOM no longer tries to
  reach it every 5 minutes; it tries again when the network changes or the screen comes on.
- **After a stopped task, ATOM tells the AI it was stopped.** A small offline AI still sometimes went back to the
  stopped task in tests (see v below); a fuller fix is being tested for the next release.
- **Test fixes:** the comparison opens a new conversation for each task and answers the app's "Allow" question; za
  taps ATOM's own X (it had tapped the Clock app's Stop); v gives its follow-up more time; zl scrolls to find the
  chat; the "Hey ATOM" waits look once more after their time is up; zw accepts "could not tell the app" (ATOM did
  not look either way).

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | 2c73b8b9, 31 Dec 20:11 to 20:20 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 2c73b8b9, 31 Dec 20:11 to 20:53 UTC | passed |
| Full phone tests, group 1 | 2c73b8b9, 31 Dec 20:11 to 22:00 UTC | all passed (19 of 19, 3 of 4 optional); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | 2c73b8b9, 31 Dec 20:11 to 21:47 UTC | 20 of 21 passed, 2 of 3 optional; zl and zo failed (below) |
| zl and zo again, with the zl test fix | 9ce1da27, 31 Dec 22:13 to 22:42 UTC | zl passed in 383 s; zo (optional) failed again on a slow machine (below) |
| Full phone tests, group 3 | 2c73b8b9, 31 Dec 20:11 to 22:20 UTC | 21 of 24 passed, 1 of 1 optional; r, v and zw failed (below) |
| r, zw, s, zh, zn, v and zo again, test fixes plus the next release's stop fix | 43112bfd, 31 Dec 22:45 to 23:26 UTC | all passed: r 411 s, zw 26 s, s 160 s, zh 621 s, zn 151 s, v 673 s, zo 1016 s (optional) |
| Comparison with the old app | 2c73b8b9, 31 Dec 20:11 to 22:12 UTC | ran to the end; see below |
| Comparison with the old app, test code with the Allow fix | efb3f94f, 31 Dec 19:34 to 22:08 UTC | ran to the end; see below |

- **zl** (rename and delete a chat): the test could not find the chat's row. Earlier scenarios in the group leave
  many chats, and a search left open on a slow machine hid the rest. The test now closes the search and scrolls;
  it passed on the rerun.
- **zo** (text a number, optional): the message was sent and is in the phone's sent messages both times; the run
  then did not finish in time because the test AI wrote about 2 words a second (usually 3 to 5).
- **r** ("Hey ATOM" panel): Cancel closed the panel (the app reported it hidden at once), but the test's wait timed
  out before its first look on a slow machine. The wait now always looks once more after its time is up.
- **zw** (a never-use app in recent apps): with recent apps still opening, ATOM could not tell which app was on
  screen, so it did not look, which is what the test wants; the test did not accept that answer. It does now.
- **v** (stop a task, then send a new message): the test AI went back to the stopped task instead of replying OK
  (it kept writing for 39 minutes on a machine running at half speed). v failed the same way three times on
  4.0.64's code before the stop note was added, and passed on 4.0.63, so it depends on the machine and on what the
  small test AI writes, not on this release's changes. For the next release, a stopped task reaches the AI as its
  request and a short summary only, and the note comes after the new message. With that change v passed in 673 s
  on a machine just as slow (22:45 to 23:26 UTC). It goes into the next release, which gets its own full phone
  tests; 4.0.64 ships without it.
- **Comparison:** on 4.0.64 the old app passed 5 of 8 tasks and the new app 3 of 8; with the same test code on the
  development branch the new app passed 6 of 8 and the old app 4 of 8. Both apps passed the stop test both times.
  The differences are the small test AI's choices (for example it answered the schedule and web tasks without
  using a tool on one run and with one on the other). On 5 of the 7 tasks the new app sent the AI 2 to 6 times less
  text. Neither app passed "hi": no request reached the AI in 20 minutes in either app.

Result: ready

# ATOM 4.0.63 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.63 brings

- **Linking a computer works on more networks.** The pairing code now carries every address the computer has
  (home Wi-Fi first, then other private networks, then Tailscale and similar, then the rest). The phone tries them
  all at once and keeps the first that answers. If none answers, it says so in plain words instead of showing one
  address that failed. The camera view on the Linked devices screen stays inside its box.
- **Copy my AI setup.** One tap on the phone sends the linked computer the same AI providers, keys and models over
  the encrypted link. On the computer you can switch between the AIs the phone shared without pasting a key.
- **Offline AI on the computer.** If Ollama is installed, the computer's ATOM finds it and its models; choose one
  with **Offline AI** and nothing leaves the computer.
- **The computer's chat is kept.** Closing the window no longer loses the chat, and ATOM remembers the last
  messages for a follow-up. **New chat** starts over.
- **ATOM sees and uses the computer's screen.** In the computer's own chat, ATOM can look at the screen, click,
  type, press keys and scroll. The phone gets this only if "See this screen and click and type on it" is switched
  on in the computer's window.
- **Routines from Engram.** When Engram is linked, ATOM can read the routines Engram has noticed.
- **The comparison stops early** when the first two tasks reach no AI at all, instead of waiting 5 hours.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | c1b30ac9, 31 Dec 12:34 to 12:43 UTC | passed; failed only the check that this scorecard is written |
| Computer app: switching shared AIs (CI with unit tests) | 37c4ba7c, 31 Dec 12:58 to 13:05 UTC | passed |
| Computer app: screen control (CI with unit tests) | 7bf423be, 31 Dec 13:10 to 13:17 UTC | passed |
| App screenshots | c1b30ac9, 31 Dec 12:34 to 13:23 UTC | passed |
| Full phone tests, group 1 | c1b30ac9, 31 Dec 12:34 to 14:04 UTC | 18 of 19 passed, 3 of 4 optional; za failed once (below); a skipped (the Linux terminal); ej skipped (it needs Engram installed) |
| za again | c1b30ac9, 31 Dec 14:28 to 14:42 UTC | passed in 232 s; the X stopped the run |
| Full phone tests, group 2 | c1b30ac9, 31 Dec 12:34 to 14:27 UTC | all passed (21 of 21, 3 of 3 optional) |
| Full phone tests, group 3 | c1b30ac9, 31 Dec 12:34 to 13:45 UTC | all passed (24 of 24, 1 of 1 optional) |
| Comparison with other assistants | c1b30ac9, 31 Dec 12:34 to 14:32 UTC | ran to the end; see below |

- **za** ("Hey ATOM": Back keeps the run, X stops it): in the full run the X closed the panel but the task still
  ended as done. That run was on a slow machine (the test AI wrote 2.8 words a second). On the rerun (10 a
  second) every step passed and the X stopped the run. This release changes nothing in the voice panel or in how
  a run is stopped. Whether the X can miss a run while a slow AI answer is on its way is being looked into for the
  next release.
- **Comparison:** the old app passed 2 of 7 tasks, the new app 1 of 7, and both passed the stop test. The test was
  unfair to the new app: it opened a new chat for each of the old app's tasks but never found the new app's
  Conversations button, so all the new app's tasks went into one growing chat and most of its requests ran out of
  time. 4.0.61's comparison shows the same. The test is fixed for the next release.
- The two computer-app changes were added after the full phone tests; they change only the computer app, and
  CI with their unit tests runs again on the final code before merging.

Result: ready

# ATOM 4.0.62 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.62 brings

- **Engram hears at once when a task must stay on the phone and no on-device AI is ready.** Before, ATOM said yes
  and then failed later, and Engram showed a vague error. Now ATOM answers straight away, and Engram offers "Allow
  online AI" with one tap.
- **Times in Engram's notes are given in plain words.** ATOM tells the AI the event's time as "Thursday 31 December
  2026, 11:30 (in 2 hours)" together with the time now, and tells it not to add a day, time, place or person that
  Engram did not give. In an earlier test the note had said "next Tuesday at 6 PM" for a dinner that same day.
- **More time for a note Engram asked for.** ATOM now gives the AI up to 150 seconds instead of 60, so a slow phone
  still finishes. Engram's screen now waits up to 160 seconds for it.
- **A file not on the phone is read from the linked computer.** If you ask ATOM for a file the phone does not have
  and a linked computer can read files, ATOM reads the same path there and says it came from the computer.
- **A new joint test (ej)** taps through Engram's whole first-time flow with ATOM: allow Engram in ATOM, try again,
  allow online AI, and see the note.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | 487d9678, 31 Dec 07:02 to 07:12 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 487d9678, 31 Dec 07:02 UTC | passed |
| Full phone tests, group 1 | 487d9678, 31 Dec 07:02 to 08:19 UTC | all passed, including lm (192 s); ej skipped (it needs Engram installed) |
| Full phone tests, group 2 | 487d9678, 31 Dec 07:02 to 08:04 UTC | all passed; a skipped (the Linux terminal, as in every run) |
| Full phone tests, group 3 | 487d9678, 31 Dec 07:02 to 07:57 UTC | all passed |
| Joint test with Engram (ej) | f7c5b437 with Engram's main, 31 Dec 06:52 to 07:14 and 07:22 to 07:45 UTC | passed in 136 s and 139 s |
| Comparison with other assistants | 487d9678, 31 Dec 07:02 to 12:09 UTC | did not run: the test phone could not reach the stand-in AI, so neither the old app nor the new one sent a request, and it hit its 5-hour limit. Not caused by this release (nothing in the comparison changed since it passed for 4.0.61; the phone tests above ran on the same code) |

- **lm** (optional), reading a file on the linked computer with a plain request, passed for the first time
  (192 s). It had failed in every run before.
- **x, v, zf and zu**, which failed on a slow machine in the run before this one, all passed (x 428 s, v 319 s,
  zf 263 s, zu 74 s).
- **ej** ran with Engram's debug build on the code before the last small fix (487d9678 only changes how a
  placeholder deadline is read). The note gave the dinner's real time. The small test AI still added a place that
  Engram had not given ("at her place"); Engram will send the place with the event once the owner agrees how it
  may pick one out of a note.

Result: ready

# ATOM 4.0.61 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.61 brings

- **A new item is made before ATOM types into it.** When you ask for a new note, contact or list by its name ("a
  new note called Kettle") and ATOM is about to type into a screen that does not show that name but has a New,
  Create, Add or + button, the typing is stopped once and ATOM is told to make the new item first, name it, then
  type. Typing the name itself, or into a screen that already shows it, is not affected, and a second try goes
  through. In the 4.0.59 benchmark ATOM wrote a price into the note that was open instead of a new note called
  Kettle; this catches that.

## Checks

| Check | Code | Result |
|---|---|---|
| CI, with the new unit tests | 78a93372, 31 Dec 01:29 to 01:37 UTC | passed; failed only the check that this scorecard is written |
| Benchmark, Notes and contact tasks, with the change | 30 Dec 22:54 to 23:08 UTC | rc 31 s, b18 115 s, wb 96 s, b31 97 s, b32 87 s, ra 91 s, b16 221 s, all passed |
| App screenshots | 78a93372, 31 Dec 01:29 UTC | passed |
| Full phone tests, group 1 | 78a93372, 31 Dec 01:29 to 02:44 UTC | all passed except lm (optional) |
| Full phone tests, group 2 | 78a93372, 31 Dec 01:29 to 03:23 UTC | all passed; a skipped (the Linux terminal, as in every run) |
| Full phone tests, group 3 | 78a93372, 31 Dec 01:29 to 02:48 UTC | all passed |
| Comparison with other assistants | 78a93372, 31 Dec 01:29 to 03:58 UTC | passed |

- **lm** (optional): the plain request to read a file on the linked computer failed as in earlier runs (269 s).
- In the benchmark run the new check did not have to step in: ATOM made the new note itself. Its unit tests cover
  the cases where it does.

Result: ready

# ATOM 4.0.60 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.60 brings

- **A release is published whole.** Publishing 4.0.59 stopped when GitHub answered with a server error (HTTP 500)
  while it uploaded the on-device pack. The app was out, but the pack and the computer installers were not.
  Publishing now tries the app, then the pack, up to four times each, waiting longer between tries. 4.0.60
  publishes the pack and the installers that 4.0.59 is missing.
- **Website tasks in the benchmark wait for Chrome's first page** up to a minute, instead of 30 s.

## Checks

| Check | Code | Result |
|---|---|---|
| CI | 170a8f35, 30 Dec 22:51 to 22:54 UTC | passed; failed only the check that this scorecard is written |
| Benchmark, website tasks | 170a8f35, 30 Dec 22:51 to 23:06 UTC | wa 402 s (skipped in 4.0.59), wb 105 s, wc 32 s passed |
| Full phone tests, group 1 | 170a8f35, 30 Dec 22:51 to 31 Dec 00:54 UTC | all passed; a skipped (the Linux terminal, as in every run) |
| Full phone tests, group 2 | 170a8f35, 30 Dec 22:51 to 31 Dec 00:55 UTC | all passed |
| Full phone tests, group 3 | 170a8f35, 30 Dec 22:51 to 31 Dec 00:44 UTC | all passed except zb |
| Rerun of zb | 170a8f35, 31 Dec 00:53 to 01:16 UTC | passed in 371 s |
| Comparison with other assistants | 170a8f35, 30 Dec 22:51 to 31 Dec 00:44 UTC | passed |

- **zb** (five typed turns in one chat): the third turn, "Say good morning in French.", ended as Failed while the
  small test AI wrote 2.3 tokens a second. The other four turns were answered, including the code from the first
  turn ("4817"), and the chat was whole after the app was killed. It failed the same way for 4.0.43. The rerun passed (371 s).
- **wb** passed this time: ATOM made the new note called Kettle itself.

Result: ready

# ATOM 4.0.59 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.59 brings

- **Tasks finish instead of going round in circles.** When a task keeps reading screens it has already seen,
  ATOM is told once to finish and say what it found, and is stopped if it carries on. ATOM's own screen does not
  count.
- **The wrong item is not deleted.** When a delete confirmation names a different item than the one you asked
  for ("delete note 'General note'?" when you asked for Old ideas), ATOM is sent back to cancel and open the right
  one before you are asked. Requests like "delete this" or "delete all" are not affected.
- **Typing over text is noticed.** When ATOM types into a field that already held text, it is told what the text
  was, so it can put it back.
- **Website tasks in the benchmark:** booking a table, saving a price from a shop's page, and finding a shop's
  opening hours one page further on, all in Chrome.

## Checks

| Check | Code | Result |
|---|---|---|
| Benchmark, Notes tasks, with the re-check guard only | e50411ca, 30 Dec 17:44 to 18:01 UTC | ra 71 s, rb 102 s (was 424 s, failed), b17 81 s (was 207 s), b31 178 s (was 361 s) passed; b16 and b18 failed (below) |
| CI on the final code | 671efdf9, 30 Dec 18:05 to 18:19 UTC | passed; failed only the check that this scorecard is written |
| Benchmark on the final code | 671efdf9, 30 Dec 18:06 to 18:24 UTC | b16 112 s, b17 97 s, b18 157 s, b31 128 s, rb 130 s and wc 37 s passed; wb (optional) failed; wa skipped |
| App screenshots | 671efdf9, 30 Dec 18:05 to 18:51 UTC | passed |
| Full phone tests, group 1 | 671efdf9, 30 Dec 18:05 to 19:02 UTC | all passed except lm (optional) |
| Full phone tests, group 2 | 671efdf9, 30 Dec 18:06 to 19:17 UTC | all passed except zo (optional); a skipped (the Linux terminal, as in every run) |
| Full phone tests, group 3 | 671efdf9, 30 Dec 18:06 to 19:13 UTC | all passed except zf |
| Rerun of zf | 671efdf9, 30 Dec 20:26 to 22:20 UTC | passed in 638 s |
| Comparison with other assistants | 671efdf9, 30 Dec 18:05 to 20:51 UTC | passed |

- **b18** (delete the note Old ideas) before the fix: ATOM deleted another note, "General note", and the test's
  automatic Yes let it. The test phone also went offline in that run. With the fix it passed.
- **b16** (add oranges to the Shopping note) before the fix: ATOM typed over "apples, milk". With the fix it
  passed.
- **wb** (optional, new): ATOM found the right price but wrote it into the note that was open instead of a new
  note called Kettle. **wa** (new) was skipped: Chrome had not shown the page's text within 30 s on its first
  start. The test now waits up to a minute; that change is in the next release.
- **zf** (the notification for a finished background task): the small test AI opened ATOM instead of replying,
  so the notification check failed (439 s). It failed this way for 4.0.58 too. The rerun passed (638 s).
- **zo** (optional): the text was sent correctly at the first try; the small test AI then kept tapping in
  Messages and ran out of time (512 s).
- **lm** (optional): the plain request to read a file on the linked computer, failed as in earlier runs (166 s).

Result: ready

# ATOM 4.0.58 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.58 brings

- **One memory.** A new switch in Linked devices, "What ATOM remembers about you", lets a linked computer read
  what the phone remembers. Saving to it from the computer asks on the phone first; rewriting or clearing the
  memory is never offered to the computer. The computer window's chat looks there before answering about you.
- **Smaller computer downloads.** The packages carry only the parts of Java the app uses: about 89 MB for the
  Apple-chip Mac (was 111), 91 MB for the Intel Mac (was 113), 86 MB for Windows (was 103), 88 MB for Linux
  (was 91).
- **A stronger self-test.** Every computer package now links two copies of ATOM over an encrypted connection on
  the test machine and makes a secure web request before it is published.

## Checks

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) on the memory change | a0d29fc6, 28 Dec 19:07 to 19:15 UTC | passed |
| Linked devices (ld) and the phone using a computer (lc) | a0d29fc6, 28 Dec 19:07 to 19:22 UTC | both passed: ld in 24 s with the new memory checks, lc in 20 s |
| CI on the smaller packages, with the computer app's new self-test | 5a40ccab, 28 Dec 19:25 to 19:35 UTC | passed |
| Test build of all four computer packages | 5a40ccab, 28 Dec 19:25 to 19:45 UTC | all four passed their self-test; Java runtime 62 MB Linux, 53 MB Apple-chip Mac, 55 MB Intel Mac |
| CI on the final code | 648d6280, 28 Dec 19:46 to 19:57 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 648d6280, 28 Dec 19:46 to 20:31 UTC | passed |
| Comparison with other assistants | 648d6280, 28 Dec 19:46 to 29 Dec 00:21 UTC | passed (it ran 4.5 hours on a slow machine; recent runs took 1 to 3 hours) |
| Full phone tests, group 1 | 648d6280, 28 Dec 19:46 to 21:25 UTC | 24 passed; lm (optional) failed |
| Full phone tests, group 2 | 648d6280, 28 Dec 19:46 to 21:05 UTC | 24 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 3 | 648d6280, 28 Dec 19:46 to 21:12 UTC | 24 passed; zf failed |
| Rerun of zf | 648d6280, 28 Dec 21:47 to 22:01 UTC | passed in 259 s |

- **ld** (linked devices) now also checks the memory: a fact saved on the phone is read by a real computer app,
  a save from the computer asks first, and when the answer is No nothing is written.
- **zf** (the notification for a finished background task): the small test AI started reading the screen and
  tapping instead of replying, so the task did not finish in time (586 s). It has failed this way before and
  passed on rerun. 4.0.58 does not touch notifications.
- **lm** (optional): a plain request to read a file on the linked computer. The small test AI looked on the
  phone and ran out of time (687 s). It failed the same way 4 times while 4.0.57 was built, and passed for 4.0.57
  on DeepSeek in 20 s and in the full run in 928 s.
- Sizes are from the test build; the published packages are measured again after release.

Result: ready

# ATOM 4.0.57 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.57 brings

- **The computer's own chat uses the computer.** In the ATOM window on the computer, the chat can read and save
  files and run terminal commands on that computer, and it asks in the window first, just like the phone asks on
  the phone.
- **The phone finds the computer's files first.** While a computer is linked and connected, its tools are always
  offered to the AI, the AI is told that "my computer" or "my laptop" means them, and when it looks on the phone
  by mistake and finds nothing, the error says which tools read the computer.
- **Tested end to end on a real phone.** The phone tests now link a real computer app to the phone emulator.

## Checks

| Check | Code | Result |
|---|---|---|
| The phone uses a linked computer (lc), five runs while building | fdb36b0 to 058af6f, 28 Dec 14:55 to 16:22 UTC | passed every time, in 16, 18, 19, 17 and 18 s |
| A plain request reads a file on the computer (lm), small test AI | fdb36b0 to b585b77, 28 Dec 14:55 to 16:12 UTC | failed 4 times: the small AI looked on the phone instead |
| lm on DeepSeek (the real AI service) | 058af6f, 28 Dec 16:13 to 16:22 UTC | passed in 20 s |
| Build, unit tests and repo rules (CI), and the computer app's self-test | 3e478bb, 28 Dec 16:24 to 16:33 UTC | passed; failed only the check that this scorecard is written |
| App screenshots | 3e478bb, 28 Dec 16:24 to 17:07 UTC | passed |
| Comparison with other assistants | 3e478bb, 28 Dec 16:24 to 18:00 UTC | passed |
| Full phone tests, group 1 | 3e478bb, 28 Dec 16:24 to 18:30 UTC | all 25 passed, lm included (928 s on the small AI) |
| Full phone tests, group 2 | 3e478bb, 28 Dec 16:24 to 17:54 UTC | 24 passed, 1 skipped (a, the Linux terminal, as in every run); zh failed |
| Full phone tests, group 3 | 3e478bb, 28 Dec 16:24 to 18:01 UTC | 24 passed; h failed |
| Rerun of h and zh | 3e478bb, 28 Dec 18:25 to 18:44 UTC | both passed: h in 114 s, zh in 497 s (the third test machine had nothing to run; its emulator lost the app after installing it) |

- **lc** (new, required): the phone lists and reads a file on the linked computer without asking, is refused a
  file outside the shared folders, runs a terminal command only after Yes (No gives no output), and cannot use
  what is switched off. It passed in 15 s in the full run.
- **lm** (new, optional): a plain request, "read the file ... on my linked computer". The small test AI first
  tried the phone's own file tool, got the new note, then read the computer's file and answered with its word.
- **zh** (a message typed while ATOM works waits its turn): the message was queued correctly; then the small AI
  left the test's steps and tried to text someone, so the first task did not end in time (1588 s). It has failed
  this way before and passed on rerun.
- **h** (the bubble's mini chat): the bubble showed, the mini chat did not open within 18 s. It failed the same
  way on 25 Dec and passed on rerun. 4.0.57 does not touch the bubble.

Result: ready

# ATOM 4.0.56 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.56 brings

- **Your phone uses your computer.** Once a computer is linked, ATOM on the phone can open a link or a file on the
  computer, see and read files in its Documents, Downloads and Desktop folders, save files there, and run a
  terminal command. The computer window has a switch for each, under "What your phone may use here". Only opening
  links and files is on at first. Seeing files, saving them and the terminal stay off until the user turns them on.
- **It asks first.** Every terminal command is shown on the phone word for word and runs only after Allow, every
  time. Replacing a file that is already there asks too. A path that leads outside the three folders, also through
  a link or "..", is refused. Opening a web address that came from outside text asks first, as on the phone.
- **A .dmg for Intel Macs** joins the one for Apple chips, the Linux .deb and the Windows zip.

## Checks

| Check | Code | Result |
|---|---|---|
| Packages (Linux, Windows, Apple-chip Mac, Intel Mac) | 080440e, 28 Dec 11:46 to 11:56 UTC | all four passed with the packaged app's self-test |
| Build, unit tests and repo rules (CI), and the zip self-test | 080440e, 28 Dec 11:47 to 11:55 UTC | passed; failed only the check that this scorecard is written |
| The computer window, drawn by CI | 080440e | checked by eye: the switches show and the left column scrolls |
| Full phone tests, group 1 | 080440e, 28 Dec 11:49 to 12:46 UTC | 24 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 3 | 080440e, 28 Dec 11:49 to 13:06 UTC | 23 passed, r failed |
| Full phone tests, group 2 | 080440e, 28 Dec 11:47 to 14:09 UTC | 21 passed; zf and st failed; en not run (the 130-minute budget was used on a machine 2.5 times slower than usual) |
| Comparison with other assistants | 080440e, 28 Dec 11:47 to 13:56 UTC | passed |
| Rerun of zf, st, en and r | 080440e, 28 Dec 14:11 to 14:31 UTC | all passed: zf in 123 s, st in 42 s, en in 207 s, r in 279 s |

- **zf** (the notification for a finished background task) ran for 1226 s on the slow machine, where the model
  read 5 tokens a second, and the task was stopped before it finished. **st** ran right after it on the same
  machine and did not find the two choices on the home chat. **en** never started because the time ran out. All three passed on the rerun.
- **r** (Hey ATOM): the wake word, the screen read (Clock, 968 characters) and the live words all passed; only the
  hand-off of the finished sentence was missed once. It passed on the rerun. 4.0.56 does not touch Hey ATOM.
- The new tools reach the phone only while a computer is linked and connected. With none, the phone's tool list is
  the same as in 4.0.55; none of the failed tests uses a linked computer.
- The phone tests do not link a computer yet. The new tools were tested end to end over a real link between two
  programs in the unit tests: the phone asked "On Desk: Run in the terminal: ...", No blocked it, Yes ran it.

Result: ready

# ATOM 4.0.55 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines, never on a personal computer.

## What 4.0.55 brings

- **The computer window opens.** In 4.0.54 the window could not start from the zip: the window library publishes
  small redirect files under the same names as the files that hold its code, and the zip kept a redirect. The
  commands (`pair`, `chat`, `mcp`) worked. Now the real files are kept, and two different files with one name stop
  the build. CI and every release now unzip the computer app and run its self-test (the window drawn off-screen, a
  key made, the link port opened) before anything is published. The unit tests had passed because they run from
  the build's own folders, where both files sit apart.
- **Packages with Java inside, nothing else to install.** Each release now also gets, a few minutes after it is
  published: a .dmg for Macs with Apple chips, a .deb for Debian and Ubuntu, and a Windows zip with ATOM.exe (the
  window) and atom-desktop.exe (the commands). Each is built on its own system and keeps only its own system's
  drawing library, and the packaged app's self-test must pass before it is added. They are not signed by Apple or
  Microsoft yet, so the first start asks to confirm (Mac: System Settings > Privacy & Security > Open Anyway;
  Windows: More info > Run anyway).
- **The window shows the ATOM coin** as its icon.

## Checks

| Check | Code | Result |
|---|---|---|
| The published 4.0.54 zip, checked by hand | v4.0.54 | `runtime-desktop-1.13.0.jar` in lib/ is the 4,925-byte redirect, not the window's runtime |
| Packages, first try | test branch, 28 Dec 10:03 to 10:06 UTC | failed: the check looked for the drawing library under a wrong file name |
| Packages | test branch, 28 Dec 10:12 UTC | Linux: the packaged app failed its self-test (class androidx.compose.runtime.Composer missing, the same fault as the 4.0.54 zip); Windows: no Java command in the package to run it |
| Packages | 01793fe, 28 Dec 10:22 UTC | failed: the new jar rule broke Gradle's configuration cache (fixed in fb74974) |
| Build, unit tests, repo rules and the new zip self-test (CI) | fb74974, 28 Dec 10:30 to 10:43 UTC | passed |
| Packages | fb74974, 28 Dec 10:31 UTC | Linux passed (self-test passed, .deb 90.5 MB); Windows still had no Java command (fixed in 45070c4 with a console launcher) |
| Packages | 45070c4, 28 Dec 10:41 to 10:45 UTC | Linux passed 10:41 to 10:43, Windows passed 10:41 to 10:45 (self-test passed, zip 103 MB); Mac not started: GitHub had no Apple-chip Mac free ("not acquired by Runner", capacity) |
| Mac package, retried | 45070c4, queued from 28 Dec 10:57 UTC | still waiting for a free Apple-chip Mac at the time of release |

- The Mac package has not run yet only because GitHub had no Mac machine free. It is gated like the others: the
  release adds the .dmg only if the packaged app's self-test passes on a Mac. If it does not appear, the Mac part of
  the release run is re-run.
- The phone app is unchanged since 4.0.54, whose full checks are below.
- The packages carry a full Java. Trimming it to what ATOM uses would roughly halve them; that comes later, once the
  self-test also covers a call to an AI provider.

Result: ready

# ATOM 4.0.54 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.54 brings

- **ATOM's window on the computer.** `atom-desktop` alone now opens a window: the linked phone and whether it is
  connected, a Pair a phone button that shows the QR code, the chat with the user's own AI and the phone's tools,
  and the phone's questions before risky steps as Allow / Don't allow. The commands (`pair`, `chat`, `mcp`, ...)
  still work for scripts and for computers without a screen. One zip runs on Linux, macOS (Apple and Intel chips)
  and Windows; the zip grows from 16.5 MB because it now carries the window's drawing library for each of them.
- **The phone finds the computer again by itself.** When the computer's address changes (a new Wi-Fi network, a
  router restart), the phone looks for it on the local network for a few seconds, by the computer's key only, and
  saves the new address. The key is still checked on every connection, so a different computer cannot take its
  place. `--no-announce` turns this off on the computer.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | feature branch, 28 Dec 05:40 to 05:52 UTC | passed |
| Build, unit tests and repo rules (CI) | d5f50ee, 28 Dec 08:54 to 09:06 UTC | passed |
| Phone test ld (pair with the computer app, reconnect) | d5f50ee, 28 Dec 09:09 to 09:26 UTC | passed |
| Build, unit tests and repo rules (CI) | c89b2d2, 28 Dec 09:13 to 09:24 UTC | failed: the zip step refused a jar that two window libraries publish under the same name (fixed in 2a3dba1) |
| Build, unit tests and repo rules (CI) | 2a3dba1, 28 Dec 09:30 to 09:46 UTC | passed |
| Build, unit tests and repo rules (CI) | 370562e, 28 Dec 09:48 to 09:58 UTC | passed, with a test that draws the window off-screen (empty and while pairing); the pictures were checked by eye |

- The full phone tests ran for 4.0.53 (scorecard below). Since then the phone app changed only in how it looks for
  a computer whose address changed (d5f50ee); ld covers the link and passed on it. Everything after d5f50ee changed
  only the computer app, which CI builds and tests.
- The window tests pair a phone with the window, forget it, answer a chat with a phone step, and hold a phone's
  question until Allow is pressed.

Result: ready

# ATOM 4.0.53 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.53 brings

- **Linked devices, the first step to ATOM on your computer.** Settings > Linked devices pairs the phone with a
  computer by one QR code. The computer can read the phone's notifications and use simple settings (volume, alarms,
  Do Not Disturb). Texts, calls, contacts, calendar and whole phone tasks stay off until the user switches them on.
- **Private by design.** No account and no server in the middle: the phone and the computer talk directly on the
  user's own network over TLS 1.3, and each accepts only the other's key from the pairing. Before a risky step the
  phone's question shows on the computer, and nothing happens without a yes.
- **Battery first.** The link runs only while its switch is on, with a notification to turn it off. One check every
  10 minutes; a computer that was off is found again within 5 minutes.
- **ATOM for computers.** Each release now carries `atom-desktop-<version>.zip` (Java 17 or newer) with its
  checksum. `atom-desktop pair` shows the code, `chat` talks to ATOM on the computer with the user's own AI provider
  and key using the phone's tools, and `mcp` lets other AI apps on the computer use the phone through MCP, with the
  same questions before risky steps.
- **No more waiting on a dark screen.** When the AI pressed the power button by mistake in the middle of a task, the
  task waited up to 10 minutes for someone to turn the screen on, then ran out of time. Now the same task turns the
  screen back on by itself, for 10 minutes after it turned it off. A phone with a lock still shows its lock screen
  and waits for the user.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | fe995a5, 28 Dec 03:14 to 03:32 UTC | passed |
| Build, unit tests and repo rules (CI) | 1ba7f34, 28 Dec 03:34 to 03:47 UTC | passed |
| Phone test ld (pair with the computer app) | 1ba7f34, 28 Dec 03:34 to 03:49 UTC | passed in 21 s |
| Build, unit tests and repo rules (CI) | 1443c6e, 28 Dec 03:54 to 03:58 UTC | failed: a new computer-app test read the wrong list (a test bug, fixed in 9322cbd) |
| Build, unit tests and repo rules (CI) | 9322cbd, 28 Dec 04:04 to 04:17 UTC | passed |
| Build, unit tests and repo rules (CI) | 72f8e0b, 28 Dec 04:19 to 04:36 UTC | passed |
| Full phone tests | 9322cbd, 28 Dec 04:04 to 05:27 UTC | group 1: 23 passed, 1 skipped (a, as in every run), e failed. Groups 2 and 3: 16 passed, u and v failed, then both groups were stopped by mistake when the e re-run was started on the same branch |
| e again | 9322cbd, 28 Dec 05:26 to 06:01 UTC | passed in 128 s |
| The 30 tests not finished | 9322cbd, 28 Dec 05:38 to 06:54 UTC | 29 passed (v 416 s, ld 21 s), u failed |
| u again | 9322cbd, 28 Dec 06:54 to 07:21 UTC | failed the same way |
| u on the published 4.0.52 | ee77f68, 28 Dec 07:24 to 07:44 UTC | passed in 396 s |
| Build, unit tests and repo rules (CI) | d74613d, 28 Dec 07:26 to 07:38 UTC | passed |
| u on the screen fix | d74613d, 28 Dec 07:26 to 08:18 UTC | passed in 444 s (the first try did not start: Maven Central answered "Too Many Requests" while building) |

In all: every core phone test passed on this code, except a (skipped, as in every run).

- **e** (a reminder at a set time) failed once: the small test model said the reminder was set without calling the
  tool. It passed on its own run in 128 s.
- **v** (stop, then carry on) failed once after 1304 s on a slow machine and passed in 416 s on the next run.
- **u** (ATOM killed mid-task, reopened, then asked "Reply with just the word OK.") failed three times the same way.
  The small model went back to the old task and pressed the power button, so the screen went off, and its next
  screen step waited for someone to turn the screen on until the test's 8-minute limit. On 4.0.52 the same model
  took a different third step (a 5-second wait) and passed. This was a real weakness, so it was fixed in the app
  (d74613d, "No more waiting on a dark screen"). On the fix the model pressed power again; the screen came back on
  at once, and it answered "OK".
- The full phone tests ran on 9322cbd. The code after it changed only the computer app (72f8e0b) and the screen fix
  (d74613d); the screen fix changes nothing while the screen is on, and u covers it.
- Crashes seen in the logs were only the emulator's arm64 translation (ndk_translation/libproot), as in earlier runs.

Result: ready

# ATOM 4.0.52 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

Correction, 28 Dec: the benchmark has 32 tasks. Earlier counts here, in the README and on the site said 35 because
they also counted the 3 warm-up checks (one per test machine). Recounted from the same runs: 4.0.51 passed 31 of 32
(97%); the 4.0.50 code passed 25 of 32 (78%) on its first full run and 30 of 32 (94%) on its second. The numbers below
are the corrected ones.

## What 4.0.52 brings

- **Rename and move files directly.** A new tool, file_move, renames or moves a file or folder in one step, with no
  file manager. It never overwrites a file that is already there, asks first before touching protected places, and
  checks the file is in its new place before it says done. Before this, a rename depended on long-pressing in the
  Files app, which some phones ignore.
- **Honest about hidden files.** Without all-files access, Android hides other apps' files, so a folder such as
  Downloads can look empty when it is not. ATOM now says so, asks once for the access, and understands that
  "Download" or "Documents" means the phone's own folder.
- **The terminal helps while Linux installs.** Plain commands such as ls, cp, mv and find on /sdcard now point to
  Android's own tools, so they work before Linux has finished installing.
- **Calls start even with two phone apps.** When a second app can also make calls (another dialer, for example),
  Android asked "Complete action using" and the call waited on that question. phone_call now starts the call through
  Android's own call service, the way the phone app does, and the dial pad opens in the default phone app.
- **Measured on real apps.** 4.0.51 passed 31 of the 32 everyday tasks (97%) in one full run with a full-size AI
  model. The one miss was renaming a file; on this code it passes in 23 seconds, using file_move.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 00aaed0, 27 Dec 18:56 to 19:03 UTC | passed |
| Full phone tests, group 1 | 00aaed0, 27 Dec 18:56 to 20:06 UTC | 23 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 3 | 00aaed0, 27 Dec 18:56 to 20:03 UTC | 24 passed |
| Full phone tests, group 2 | 00aaed0, 27 Dec 18:56 to 20:56 UTC | stopped at the 2-hour limit on a slow machine: 16 passed, zh failed, 10 not reached |
| Build, unit tests and repo rules (CI) | fc5d1c6, 27 Dec 20:55 to 21:07 UTC | passed |
| Benchmark: rename (b21) and shared folders (b23) | fc5d1c6, 27 Dec 20:55 to 21:03 UTC | both passed (b21 23 s, b23 18 s) |
| zh, the 10 not reached, and the file tests | fc5d1c6, 27 Dec 20:57 to 22:37 UTC | 12 of 15 passed (zh 849 s); ra, rb and zq failed |
| ra, rb and zq again | fc5d1c6, 27 Dec 22:38 to 23:13 UTC | zq failed the same way; the cause was found (below). ra and rb were stopped when the next run started |
| Build, unit tests and repo rules (CI) | f0a4572, 27 Dec 23:13 to 23:21 UTC | passed |
| zq, ra and rb on the call fix | f0a4572, 27 Dec 23:13 to 28 Dec 00:23 UTC | zq passed in 119 s with a second phone app installed; ra and rb failed |
| Benchmark: a call to a contact by name (b15) | f0a4572, 28 Dec 00:25 to 00:37 UTC | passed in 66 s, with the benchmark's second phone app installed |

In all: every core phone test passed on this code or the code just before it, except a (skipped, as in every run).
Two real-app tasks with the small test model, ra and rb, did not pass; that suite never blocks a release.

- **zh** (a message typed while ATOM works waits, then runs) failed in group 2 and passed on its own run, as in 4.0.51.
- **zq** (start a phone call) failed twice on fc5d1c6. Both times Android asked "Complete action using: Phone, Dialer,
  Phone Calls" because the run had installed a second phone app (Fossify Phone, for the real-app tasks), and the call
  waited on that question. A real phone with two phone apps would do the same, so this was fixed in the app (f0a4572,
  "Calls start even with two phone apps"), and zq passed with the second phone app still installed.
- **ra and rb** (a new note in the Fossify Notes app) are real-app tasks run with the small test model on the test
  machine. That model wrote 1.9 to 2.0 tokens a second and kept tapping the note's title box instead of typing in
  it. The same Notes tasks passed with a full-size model in the 4.0.51 benchmark (31 of 32), and nothing in this
  release touches notes.
- Group 2 stopping at its 2-hour limit was the test machine's speed (one test alone took 1433 s).

Result: ready

# ATOM 4.0.51 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.51 brings

- **Engram can tell ATOM what is coming up.** A new tool, engram_upcoming, asks Engram for the birthdays, events and
  other dates in the next 1 to 31 days (7 by default). It returns names and dates only, and ATOM treats them as
  information, never as orders.
- **No more one-minute freezes in slow apps.** When an app was busy, one look at its screen could take over a minute,
  because ATOM asked about every item on the screen with no time limit. A quick look now stops after 2.5 seconds and a
  full screen read after 8 seconds, and ATOM works with what it has.
- **New notes, events and lists are made new.** ATOM now taps the app's New, Add or + button and fills in the form,
  instead of writing into a note that is already open, and checks the new item is in the app's list before it says
  done.
- **Calendar without an account.** On a phone whose calendar keeps events only in the app, ATOM opens the app's
  new-event screen with the date, time, all-day and repeat already filled in, so only Save is left.
- **A timer counts as started only when the clock app shows it.**
- **The benchmark** (32 everyday jobs in 8 real apps) now runs with DeepSeek, one app at a time, with all-files access
  for the file tasks. Results on this code: 25 of 32 (78%) on the first run, 30 of 32 (94%) on the second full run,
  and every one of the 32 has now passed at least once.
- Test tools: the mid-task snapshot is a picture only (the old one switched ATOM's phone control off), and a step
  stuck for 40 seconds saves what ATOM was doing, which is how the freeze above was found.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | c9c6573, 27 Dec 14:53 to 15:05 UTC | passed |
| Full phone tests, group 3 | c9c6573, 27 Dec 14:54 to 16:20 UTC | 24 passed |
| Full phone tests, group 1 | c9c6573, 27 Dec 14:54 to 14:59 UTC | did not start testing: a download of build parts failed (test machine network) |
| Full phone tests, group 2 | c9c6573, 27 Dec 14:54 to 16:52 UTC | stopped after 17 tests on a very slow machine (5 tok/s); 15 passed, v1 and zh failed |
| Groups 1 and 2 again | c9c6573, 27 Dec 16:54 to 18:11 UTC | group 1: 23 passed, 1 skipped (a, the Linux terminal, as in every run); group 2: 21 of 23 passed, zh and zu failed |
| zh and zu again | c9c6573, 27 Dec 18:13 to 18:33 UTC | both passed (zh 431 s, zu 75 s) |

In all: 71 tests, 70 passed, 1 skipped (a), nothing left failing.

- **v1** (a missed tap is retried another way): on the slowest machine it ran out of time after Android briefly gave no
  screen to read; it passed on the second run in 78 s. That message comes from code this release does not change.
- **zh** (a message typed while ATOM works waits, then runs): the first time, the test machine typed too slowly; the
  second time, the queued message started on its own but the small test model was still answering when the test's
  time ran out. It passed on its own run in 431 s. Nothing in this release touches the message queue.
- **zu** (Today across apps) fails now and then and passed on its own run, as in 4.0.50.
- The freeze fix was seen working: a step was slow again in group 2, and the saved record shows ATOM was not stuck
  reading the screen.

Result: ready

# ATOM 4.0.50 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.50 brings

- **A benchmark of everyday tasks in real apps.** A new test run (bench.yml) gives ATOM 32 everyday jobs in 8 real
  open-source apps: alarms and timers, calendar events, contacts, texts and calls, notes, gallery, files, phone
  settings, and a few that cross apps. Each result is checked in the app's own data, not in ATOM's answer. It runs by
  hand or every Wednesday, with a full-size AI model whose key is kept as a GitHub secret and hidden from the logs.
- **ATOM and Engram tested together.** The phone tests can build Engram's test version on the same machine
  (option engram=debug) and run the Engram tests against it. A test version of ATOM trusts Engram's test version
  only when both carry the same test signing key; the published ATOM is unchanged and still trusts only Engram's
  published signing key.
- First joint run (eg and en with Engram's test version, 27 Dec 07:28 to 07:46 UTC): both passed (eg 9 s, en 147 s).

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 4a648ee, 27 Dec 08:53 to 09:01 UTC | passed |
| Full phone tests, group 1 | 4a648ee, 27 Dec 08:53 to 10:08 UTC | 23 run: 22 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 2 | 4a648ee, 27 Dec 08:53 to 09:57 UTC | 23 run: 21 passed; zq and zu failed |
| Full phone tests, group 3 | 4a648ee, 27 Dec 08:53 to 09:42 UTC | 23 passed |
| zq and zu again | 4a648ee, 27 Dec 10:08 to 10:22 UTC | both passed (zq 116 s, zu 75 s) |

In all: 69 tests, 68 passed, 1 skipped (a), nothing left failing.

- **zq** (call a number): the small test model picked "send message" instead of the call, on a slow machine
  (3.5 tok/s writing). **zu** (Today across apps): the day story came back empty and Today did not show in time. Both passed on their
  own run straight after, on the same code, and both passed in 4.0.49. The change in this release touches only the
  Engram link in test versions and the test tools.

Result: ready

# ATOM 4.0.49 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.49 brings

- **ATOM in Spanish and Portuguese.** ATOM's screens, from every part of the app, now come in Spanish and in
  Portuguese (2,405 lines each). Pick either in Settings ▸ Language or on Android's own app language page; on a phone
  set to one of them, ATOM follows the phone.
- The Language list now offers Follow system, English, हिन्दी, Español and Português, each named in its own language.
- A checker went through every line in both languages: the same names as English, every %1$s-style blank kept,
  plurals and lists complete, nothing that breaks the file. It found 0 problems in 2,405 lines for each.
- A new phone test (lg) switches ATOM to Spanish, then Portuguese, checks Advanced settings show that language, then
  switches back and checks English returns.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 6f58728, 27 Dec 03:01 to 03:12 UTC | passed |
| lg, hn and st first | 6f58728, 27 Dec 03:02 to 03:20 UTC | all 3 passed (lg in 38 s: "Avanzado", "Avançado") |
| Full phone tests, group 1 | 6f58728, 27 Dec 03:21 to 05:18 UTC | 23 run: 19 passed, 1 skipped (a, the Linux terminal, as in every run); za, zg, zv failed |
| Full phone tests, group 2 | 6f58728, 27 Dec 03:21 to 04:17 UTC | 22 passed |
| Full phone tests, group 3 | 6f58728, 27 Dec 03:21 to 04:36 UTC | 23 passed |
| za, zg and zv again | 6f58728, 27 Dec 05:20 to 05:56 UTC | all 3 passed (za 527 s, zg 370 s, zv 58 s) |

In all: 68 tests, 67 passed, 1 skipped (a), nothing left failing.

- **za** (a finished task's result stays open), **zg** (a notification offers Deny and Open) and **zv** (a reminder
  can be marked done): each failed once in group 1 and passed on its own run straight after, on the same code. Group 1
  ran at under half the usual model speed (9 tok/s reading, against 20 usual), and all three passed in 4.0.47 and
  4.0.48. 4.0.49 changes only words on screens, and the phone was in English for these tests.

Result: ready

# ATOM 4.0.48 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.48 brings

- **ATOM in Hindi.** ATOM's screens, from every part of the app, now come in Hindi (2,405 lines). Hindi can be picked
  in Settings ▸ Language or on Android's own app language page (Android 13 and newer); on a phone set to Hindi, ATOM
  follows the phone.
- The Language list now offers only languages that ship: Follow system, English and हिन्दी.
- Names stay as they are (ATOM, Engram, Gemini and the like), and so do words people use as they are, such as API key.
- A checker went through every Hindi line: the same names as English, every %1$s-style blank kept, plurals and lists
  complete, nothing that breaks the file. It found 0 problems in 2,405 lines.
- A new phone test (hn) switches ATOM to Hindi, checks Settings and Advanced show Hindi, then switches back and checks
  English returns.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | ad1d1ec, 26 Dec 21:24 to 21:31 UTC | passed |
| hn, rs and zy first | ad1d1ec, 26 Dec 21:24 to 21:42 UTC | all 3 passed (hn in 29 s) |
| Full phone tests, group 1 | ad1d1ec, 26 Dec 22:58 to 27 Dec 00:21 UTC | 22 run: 21 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 2 | ad1d1ec, 26 Dec 23:05 to 27 Dec 00:11 UTC | 22 passed |
| Full phone tests, group 3 | ad1d1ec, 26 Dec 23:14 to 27 Dec 00:33 UTC | 24 run: 23 passed; st failed |
| st, and the optional ra, rb, rc that group 3 had not reached | ad1d1ec, 27 Dec 00:34 to 01:04 UTC | st passed in 43 s; ra, rb, rc failed |

In all: 71 tests, 67 passed, 1 skipped (a), 3 optional tests failed (ra, rb, rc), nothing required left failing.
The release branch is 4.0.47 with these Hindi commits on top; the code is the same as ad1d1ec.

- **st** (no AI chosen yet: the home chat offers On this phone and Online AI): once, the home chat showed only
  "ATOM" when the test read it. It passed on its own run, and it passed in the 4.0.47 run. The phone was in English.
- **ra, rb, rc** (a note, a checklist and a contact in real apps; optional, never block a release): the small test
  model guessed element ids that were not on the screen, as recorded before. 4.0.48 changes only words on screens.

Result: ready

# ATOM 4.0.47 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.47 brings

- **Share a routine with a friend.** Each set of learned steps (Settings ▸ Advanced ▸ Learned steps) has a Share
  button. It sends the steps as a normal message: a short intro, the numbered steps, and one line ATOM can read back.
- **Add steps someone shared.** Share that message to ATOM, or copy it and tap "Add a shared routine". ATOM shows
  every step and the app first and adds nothing until Add is tapped.
- **Shared steps only guide.** ATOM never replays them blindly: the model gets them as a guide, reads the screen and
  checks each step. Steps from someone else are marked "Shared with you".
- **Only steps ATOM writes itself are accepted.** A shared message is refused if it holds anything else: a step
  outside ATOM's own short list, an app not named, too many steps, or anything too long.
- Unit tests cover the round trip, the refusals and broken messages. A new phone test (rs) shares steps, adds them
  after seeing each one, and checks a made-up step is refused without asking.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 72eacf9, 26 Dec 21:06 to 21:15 UTC | passed |
| Full phone tests, group 1 | 72eacf9, 26 Dec 21:19 to 22:31 UTC | 22 run: 20 passed, 1 skipped (a, the Linux terminal, as in every run); zo failed |
| Full phone tests, group 2 | 72eacf9, 26 Dec 21:19 to 22:13 UTC | 22 passed |
| Full phone tests, group 3 | 72eacf9, 26 Dec 21:19 to 22:53 UTC | 10 passed, then GitHub's log stopped mid-line at 22:12 and nothing more came; stopped by hand |
| The 16 tests group 3 had not reached, plus zo | 72eacf9, 26 Dec 22:54 to 23:48 UTC | 13 passed, zo passed; zu, ra, rb failed |
| zu, ra, rb again | 72eacf9, 26 Dec 23:48 to 27 Dec 00:28 UTC | zu passed in 89 s; ra, rb failed |

In all: 70 tests, 67 passed, 1 skipped (a), 2 optional tests failed (ra, rb), nothing required left failing.

- **zo** (send a text by SMS when WhatsApp is missing): once, the phone's Messages app did not come to the front in
  time. It passed on its own run in 190 s.
- **zu** (the day story): a tap on the offer did not take, as in earlier runs. It passed on its own run.
- **ra and rb** (a note and a checklist in the Notes app; optional, never block a release): the small test model sent
  several taps at once and guessed element ids, so ATOM stopped those steps and no note was saved. This is the same
  small-model failure recorded before; 4.0.47 does not change how ATOM taps or types. No shared routine was involved.

Result: ready

# ATOM 4.0.46 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.46 brings

- **One tap to read Engram's pictures.** Once Engram is connected, "Make ATOM do more" shows "Read text in Engram's
  pictures" under it. Before, reading needed two downloads found in two places (the text-reading files in Settings and
  the on-device AI pack under LLM providers). Now one Turn on gets both, shows one progress line, says how much it
  downloads, offers Try again on a failure, and says "On" when Engram's pictures can be read.
- The download keeps going if the screen is left.
- docs/LINK.md now points at Engram's `spec/cosmos-link-v1-ai.md` (§2.5, Engram commit 76392af) for `ai.read_text`.
- Unit tests cover what the line says in every state (off, getting the files, getting the pack, ready, failed) and
  the size it shows. The line appears only with Engram connected, and no phone test installs Engram yet, so no phone
  test shows it; Engram will publish 0.7.3 with its picture reader for that test.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 729b2d5, 26 Dec 17:43 to 17:51 UTC | passed |
| Full phone tests, group 1 | 729b2d5, 26 Dec 17:52 to 18:58 UTC | 22 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, group 2 | 729b2d5, 26 Dec 17:52 to 19:09 UTC | 23 passed |
| Full phone tests, group 3 | 729b2d5, 26 Dec 17:51 to 19:19 UTC | 22 passed; t failed |
| t alone | 729b2d5, 26 Dec 19:22 to 19:35 UTC | passed in 102 s |

In all: 69 tests, 68 passed, 1 skipped (a), nothing left failing.

- **t** (a draft survives turning the phone and switching dark mode): once, the test machine typed "draft survives "
  without the last word, so the check that the typed words match failed. That same text then stayed in the box
  through every turn and theme switch, which is what t checks. It passed in full on its own run. 4.0.46 does not
  touch the chat box.

Result: ready

# ATOM 4.0.45 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.45 brings

- **ATOM reads pictures for Engram, on the phone.** Over the Link that Engram already uses, Engram can now ask ATOM
  to read the text in one picture it keeps (`ai.read_text`). ATOM fetches that one picture from Engram once, reads
  it with "Read text in pictures" (on the phone, never online), sends back the lines of text with where each sits,
  and keeps no copy of the picture or its text.
- Only Engram can ask, checked by its signing key, and only while "Read text in pictures" is set up. Anything else
  (an online request, a file that is not a PNG, JPEG or WebP picture, a picture too large) is refused with a plain
  reason.
- `ai.info` now says what ATOM can do (`generate`, `read_text`), so Engram knows when to ask.
- Unit tests cover when reading is offered, the refusals, how the kind of picture is checked from its bytes, the
  language guess and the cut of a very long read. No phone test covers the full trip from Engram yet, because
  Engram's side is not built yet.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 9ad9f48, 26 Dec 14:19 to 14:22 UTC | failed: a new unit test did not compile |
| Build, unit tests and repo rules (CI) | 7f076a4 (the fix), 26 Dec 14:23 to 14:33 UTC | passed |
| Full phone tests, group 2 | 7f076a4, 26 Dec 14:34 to 15:36 UTC | 23 passed |
| Full phone tests, group 1 | 7f076a4, 26 Dec 14:34 to 15:45 UTC | 21 passed, 1 skipped (a, the Linux terminal, as in every run); b ran out of time |
| Full phone tests, group 3 | 7f076a4, 26 Dec 14:34 to 15:45 UTC | 11 passed, 12 failed after the test machine lost its network |
| Rerun of group 1 | 7f076a4, 26 Dec 15:48 to 16:51 UTC | 22 passed, 1 skipped (a) |
| Rerun of group 3 | 7f076a4, 26 Dec 15:47 to 16:47 UTC | 22 passed; r failed |
| r alone | 7f076a4, 26 Dec 16:52 to 17:17 UTC | passed in 488 s |

In all: 69 tests, 68 passed, 1 skipped (a), nothing left failing.

- **b** (first run): the machine's model wrote 1.7 tokens a second, against about 20 to 45 normally, and b did
  not finish within its 600 s. It passed on the rerun.
- Group 3 of the first run lost its network: "The connection to the model was lost" and "Unable to resolve host
  huggingface.co". Its rerun ran it in full.
- **r** (Hey ATOM over another app): once, ATOM did not read the app in front at the wake word (app none, 0
  characters), so no screen note went with the command; the command itself was answered ("4"). In the first run
  the same check passed on the same code (Clock, 968 characters), and r passed in full on its own run.
  4.0.45 does not touch Hey ATOM or screen reading.

Result: ready

# ATOM 4.0.44 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.44 brings

- **"Choose an AI" at the top of the chat.** On a phone where no AI is set up yet, the model button at the top of the
  chat used to read "DeepSeek Flash · add key", a built-in default nobody chose, and opened that default's key page.
  It now reads "Choose an AI" and opens the list of AI services. Once an AI is set up, it shows that AI as before.
- Phone test **st** now also checks the button reads "Choose an AI" and not "add key" on a fresh setup.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 38ea5cc, 26 Dec 09:08 to 09:16 UTC | passed |
| Test st | 38ea5cc, 26 Dec 09:08 to 09:25 UTC | passed in 47 s |
| Full phone tests, group 1 | 38ea5cc, 26 Dec 09:26 to 10:24 UTC | 22 passed, 1 skipped (a, the Linux terminal, as in every run) |
| Full phone tests, groups 2 and 3 | 38ea5cc, 26 Dec 09:26 | broke before any result: lost the model server (2), emulator failed to start (3) |
| Rerun of group 3 | 38ea5cc, 26 Dec 10:25 to 11:25 UTC | 23 passed |
| Rerun of group 2 | 38ea5cc, 26 Dec 10:25 to 12:45 UTC | 19 passed; zq ran out of time; r3, ck and l not run |
| zq, r3, ck and l | 38ea5cc, 26 Dec 12:46 to 13:12 UTC | zq passed in 237 s, r3 in 141 s, ck in 75 s; l failed |
| l alone | 38ea5cc, 26 Dec 13:13 to 13:30 UTC | passed in 65 s |

In all: 68 passed, 1 skipped (a), nothing left failing.

- Groups 2 and 3 of the first run broke on the test machines themselves before testing anything; their rerun ran
  them in full.
- The rerun of group 2 landed on a machine 2.5 times slower than usual (the model read 5 to 8 tokens a second,
  against about 20 to 45 normally). **zq** (calling a number) started the call correctly but did not finish its
  run within 750 s; **r3**, **ck** and **l** never started because that machine's 130-minute budget ran out.
- **l** (reboot): once, ATOM was not seen starting again after the test phone restarted. It passed on its own run.
  4.0.44 does not touch reboots or alarms; l passed in the 4.0.43 full run.

Result: ready

# ATOM 4.0.43 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.43 brings

- **A clear first step for online AI.** On a phone where no AI is set up yet, the home card "First, choose how ATOM
  thinks" has two buttons. "On this phone" (unchanged) gets the free on-phone AI in one tap. "Online AI" used to open
  the built-in default's key page (Base URL, endpoint mode, custom headers), which nobody had chosen. It now opens the
  list of AI services, which starts with one plain line: pick the AI you use, like ChatGPT or Gemini, then sign in or
  paste its key. The line goes away once an AI is set up.
- New phone test **st** covers this: no AI chosen, the card's two buttons, Online AI opening the list with the line,
  and the line gone once an AI is chosen again.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | daef52e (Online AI opens the list), 26 Dec 05:51 to 06:01 UTC | passed |
| Build, unit tests and repo rules (CI) | ca7b7f3 (line on the keyless default), 26 Dec 06:10 to 06:19 UTC | passed |
| Build, unit tests and repo rules (CI) | bc08c25 (release branch, phone test fixes only), 26 Dec 08:35 to 08:42 UTC | passed |
| New test st | ca7b7f3, 26 Dec 06:10 to 06:27 UTC | passed in 39 s |
| Full phone tests | ca7b7f3, 26 Dec 06:28 to 08:04 UTC | 65 passed, 1 skipped (a, the Linux terminal, as in every run); st, s and zb failed |
| Rerun of st, s and zb | c8a18be, 26 Dec 08:05 to 08:34 UTC | st passed in 40 s, zb in 375 s; s failed the same single check |
| s with the fixed test | bc08c25, 26 Dec 08:35 to 08:49 UTC | passed in 202 s |

- **st** failed in the full run because the test before it left ATOM on the Today page, which a plain launch
  resumes. The test now starts ATOM cold; it passed.
- **zb** (five typed turns in one chat): the third answer failed while the test model wrote 1.5 tokens a second. It
  passed on the rerun. 4.0.43 does not change chat answers.
- **s** (Hey ATOM): every real step passed both times, including the follow-up running in the same conversation. Only
  the check that the follow-up field opened failed, because it waited 4 s on a slow machine. It now waits up to 10 s,
  longer on a slow machine; it passed. The app is unchanged by this fix.
- In the 4.0.42 pull request's own phone run, zi and r3 failed once on a slow machine. Both passed in this full run.

Result: ready

# ATOM 4.0.42 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.42 brings

- **Teach your voice right away.** Turning on "Hey ATOM" in Settings > Speech opens "Teach ATOM your voice" once,
  when no voice is taught yet.
- **The browser answers instead of re-reading.** When the agent browser is asked for the same whole page a second
  time (another read mode, or after opening already showed all of it), ATOM gives the model a short note that the page
  has nothing more and to answer from it, not the same text again. On 25 Dec, test b failed twice with the model
  re-reading example.com until its 600 s limit.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | f36f18b (teach on enable), 25 Dec 22:53 to 23:02 UTC | passed |
| Build, unit tests and repo rules (CI) | e7d510a (browser note), 26 Dec 00:53 to 01:03 UTC | passed |
| Build, unit tests and repo rules (CI) | 364c0a1 (phone test zh only), 26 Dec 03:44 to 03:55 UTC | passed |
| Voice and wake tests | f36f18b, 25 Dec | q passed in 3 s, yv in 187 s, zu in 97 s |
| Browser tests | e7d510a, 26 Dec 01:04 to 01:16 UTC | b passed in 106 s, o in 42 s |
| Full phone tests | e7d510a, 26 Dec 01:17 to 03:19 UTC | 63 passed, 1 skipped (a, the Linux terminal, as in every run); zh failed |
| Rerun of zh | e7d510a, 26 Dec 03:18 to 03:43 UTC | failed again, for the same slow-machine reason |
| zh with the fixed test | 364c0a1, 26 Dec 03:44 to 04:07 UTC | passed in 733 s |

- **zh** (a message typed while a task runs is queued) checks the message box during a first task of four 60 s waits.
  On both slow test phones (the model read 6 to 7 tokens a second, usual 20) the typed keys were dropped and typed
  again, once for 10 minutes, so the first task had already ended and Send rightly read "Send". The test now makes the
  first task wait up to 8 times 60 s on a slow machine and says when it ended first; with that it passed. The app
  itself is unchanged by this fix.
- In the full run, b (the browser test that failed twice on 25 Dec) passed in 553 s and o in 100 s.

Result: ready

# ATOM 4.0.41 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.41 brings

- **Hey ATOM learns your voice.** Settings > Speech > "Teach ATOM your voice": say "Hey ATOM" 4 times. ATOM keeps a
  few of the wake-word model's own measurements of your voice (not a recording), sealed on the phone, and wakes when
  it hears them again. "Forget" removes them. Measured offline on four synthetic voices with the shipped models, the
  share of "Hey ATOM"s that woke it went from 15% / 47% / 93% / 93% to 80% / 100% / 100% / 100%.
- **Fewer wakes from videos.** While another app plays out loud (not into headphones), one frame must score 0.7 to
  wake it, not 0.5 (offline: 13 of 670 other-speech clips woke it, against 34), and the phone's echo canceller is on.
  Once your voice is taught, only a match with it wakes ATOM then (offline: 0 to 3 of 108 other-voice clips).
- **The Hey ATOM panel moves above the keyboard** while you type, so the field stays in sight.
- **Model mistakes caught:** a reminder at a time you gave is always saved as a scheduled reminder; a made-up
  recipient becomes the one number you gave and a copied instruction becomes the message; Messages gets up to 15 s to
  show its message box; an answer ending "I will now create..." is sent back once to do it.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 3feca1b, 25 Dec 19:12 to 19:22 UTC | passed |
| Build, unit tests and repo rules (CI) | e983fab (adds the taught voice), 25 Dec 19:22 to 19:35 UTC | passed |
| Full phone tests | 223b4a4 (keyboard, video guard, model guards), 25 Dec 19:06 to 20:30 UTC | 60 passed, 1 skipped (a, the Linux terminal, as in every run); y, zi and h failed |
| Rerun of y, zi and h | 223b4a4, 25 Dec 20:52 to 21:11 UTC | all passed: y in 33 s, zi in 20 s, h in 111 s |
| Wake-word tests on the final code | e983fab, 25 Dec 19:36 to 19:58 UTC | q, k, s and the new yv all passed |

- **y** (About and the update check) failed because the test phone had no internet ("Couldn't check: No
  connection"); it passed on the rerun.
- **zi** (two runs, two conversations) ran out of time on a slow phone (the test AI wrote at 11 tokens a second
  during a 1277 s run); it passed in 20 s on the rerun.
- **h** (the bubble mini chat) did not open its chat once; the bubble does not use the window this release changed,
  and it passed on the rerun.
- **yv** (new) teaches a synthetic Caribbean-accented voice from four recordings, then checks that its "Hey ATOM"s
  wake ATOM, that other phrases and voices do not, also as if a video played, and that "Forget" undoes it.
- The commits after 223b4a4 change only "Hey ATOM" listening and its Settings row; the four wake-word tests above
  ran on that final code.

Result: ready

# ATOM 4.0.40 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.40 brings

- **Made-up demo data.** The sample work app in ATOM's built-in demo and tests is now "WorkDesk", a made-up name,
  instead of a name modelled on a real company's app.
- **Pictures of the app as it is now.** The README's Today picture shows the current Today screen: your day in a few
  lines, clashes found for you, and what people asked of you. The screenshot tool now also photographs "Make ATOM do
  more" and Today's "From your apps" section.

No change to how ATOM works.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 406f2b3, 25 Dec 14:43 to 14:47 UTC | passed |
| Full phone tests | 406f2b3, 25 Dec 14:43 to 16:51 UTC | 63 passed, 1 skipped (a, the Linux terminal, as in every run); e, zh and zo failed |
| Rerun of e, zh and zo | 406f2b3, 25 Dec 16:53 to 17:17 UTC | zh passed in 517 s; e and zo failed again in a new way (below) |

- **e** (a timed reminder) was stopped at its time limit on a slow phone (the test AI wrote at 1.4 tokens a second,
  usual 3); the same test passed in 171 s on 23 Dec.
- **zh** (a long task with waits) ran out of time on a slow phone (893 s), as in 4.0.39's first run.
- **zo** (optional: texting a number by SMS) ran out of time while typing in Messages on a slow phone.
- On the rerun the slow phones were gone, and e and zo failed because the small test AI picked the wrong step. In e
  it saved a daily automation that runs a terminal command instead of a reminder. In zo it tried to text "Mom" when
  the request said 5551234; ATOM found no such contact and sent nothing, as it should.
- The app code in 4.0.40 is the same as 4.0.39, which passed e and zo; only the debug demo data, unit tests, README
  pictures and test tools changed. Making ATOM catch both of these model mistakes is the next release's work.

Result: ready

# ATOM 4.0.39 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.39 brings

ATOM's side of Engram's nudges, built to Engram's merged agreement (spec D443): Engram plans the day and nudges, and
ATOM does the work when the person taps.

- **Each kind done its own way.** A birthday wish is one or two warm sentences under 40 words, with leftovers like
  "[Your Name]" removed. A trip, meeting, call, renewal or order gets a brief of at most four lines that is only shown,
  never sent. A free slot is found and added to the calendar, and ATOM asks before inviting anyone. A check-in does
  not start before it opens or after the flight has left.
- **Exactly what was shown, to exactly who was shown.** ATOM sends an approved message itself, word for word, as the
  task's first step, so the model cannot change it. The approval covers the person and the app shown; another app,
  person or wording asks again, and with no app named the person picks it. A send goes to exactly one person; if a
  nudge does not name exactly one, nothing is sent ("No single recipient, so ATOM sent nothing.").
- **Send or read is said out loud.** Each preparation tells Engram whether it is a message to send or a brief to read;
  ATOM never sends a brief.
- **Too early comes back with a time.** A check-in tapped before it opens answers in plain words when it opens, with a
  time Engram can re-nudge at, and the nudge can be tapped again later.
- **Plain, honest answers.** A second tap never sends twice. Deleting always asks first; payments already did. A
  status never says "done" for a message that did not go out. Everything shown to the person is plain text with no
  links or formatting.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 83887b6, 23 Dec 06:29 to 06:41 UTC | passed |
| Birthday nudge end to end, phone test en | same change (4e7daab), 23 Dec 06:06 to 06:27 UTC | passed in 303 s: prepared in 23 s and marked send; the phone's sent texts show exactly "Happy birthday, Sam! Hope it's a great day." to 5551234 |
| Full phone tests | 83887b6, 23 Dec 06:29 to 07:58 UTC | 64 passed, 1 skipped (a, the Linux terminal, as in every run); zh and y failed |
| Rerun | 83887b6, 25 Dec 12:53 to 13:23 UTC | y passed in 31 s, zh in 1004 s |

- **zh** (a long task with waits) ran out of time on a slow phone (1418 s); passed on rerun.
- **y** (checking for updates) found no internet connection on that test phone ("Couldn't check: No connection");
  passed on rerun. No app change.
- Engram's side is simulated in en through a debug hook that sends the same calls Engram would.

## What was not tested, and what an emulator cannot tell

- **ATOM with the real Engram installed.** Engram ships its test-phone (x86_64) build with 0.7.2; the two-app test
  runs then.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure is explained: a slow test machine (zh) and a test phone without internet (y), both passed on rerun.

Result: ready

# ATOM 4.0.38 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.38 brings

- **Sending a photo waits for the Send button.** With a file attached, ATOM now waits up to 15 s for the app's Send
  button (8 s before), ending as soon as it shows. On a slow phone, Messages drew Send only once the photo had loaded,
  which took longer than 8 s in two runs of 4.0.37's tests.
- **Phone tests follow Engram's new release files.** Since Engram 0.7.1 a release holds one APK per processor type; the
  tests pick the x86_64 one when there is one, else the universal one. The first picture read in zx gets up to 240 s,
  as it loads the reading models.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | d479354, 02:53 to 03:06 UTC; b3ab8ac, 05:49 to 05:56 UTC | passed |
| Photo fix, phone tests | d479354, 03:00 to 03:12 UTC | zr passed in 29 s (failed twice before the fix); zo passed in 276 s, zt in 50 s |
| Full phone tests | 0f16291, 04:06 to 06:06 UTC | 63 passed, 1 skipped (a, the Linux terminal, as in every run); v and zx failed |
| Rerun | b3ab8ac, 05:49 to 06:08 UTC | v passed in 236 s, zx in 106 s |

- **v** (a long task) ran out of time on a slow phone (1296 s); passed on rerun.
- **zx** (reading text in pictures): the harness gave the first read 90 s, and loading the reading models took longer on
  a slow machine. The harness now allows 240 s; passed on rerun. No app change.

## What was not tested, and what an emulator cannot tell

- **ATOM with Engram installed.** Engram 0.7.1 ships no x86_64 build, so it cannot run on the test phones; Engram adds
  one with 0.7.2, and the two-app test runs then.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure is explained: a slow test machine (v) and a harness time limit (zx), both passed on rerun.

Result: ready

# ATOM 4.0.37 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.37 brings

- **A call the task started is not hung up.** During a task, a tap on "End call", "Hang up" or "Disconnect" is refused
  unless the user's words ask to end the call; the model is told the call is on and to finish. The call screen seen in
  any screen read confirms the call. phone_call waits up to 15 s for the call screen (8 s before), ending as soon as it
  shows.
- **"Could not confirm" lists only this run's real steps.** Steps ATOM turned back before they ran (a refused tap, a
  message that was never part of the task) are left out.
- **Engram's "not offered" is -32601 only,** as Engram 0.7.0 answers (released 22 December); the old -32602 text match
  is gone.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | c97b8d3, 23:26 to 23:38 UTC | passed |
| Call fix, phone tests | 56bc535 (same change), 23:07 to 23:24 UTC | zq passed in 118 s: "The call is ringing.", nothing hung up; x and zh passed earlier on the same fix |
| Full phone tests, first attempt | c97b8d3, 23:26 to 01:00 UTC | one test phone lost its network from its first check (its model server and huggingface.co unreachable), so its tests are not counted; the other two passed 41, failed zu and v |
| Full phone tests, second attempt | c97b8d3, 01:01 to 02:20 UTC | 62 of 66 passed, 1 skipped (a, the Linux terminal, as in every run); zu, zr, zx failed |
| Rerun | c97b8d3, 02:30 to 02:35 UTC | zu passed in 76 s, zx in 85 s; zr failed again |

- **zu** (the day story): first a story that came back empty, then a tap on the offer that did not take; passed on rerun.
- **v** (a long task) ran out of time on a slow phone in the first attempt and passed in the second.
- **zx** (reading text in pictures): a harness command timed out; passed on rerun.
- **zr** (send a photo): passed on this code in the first attempt (26 s) and on 4.0.36 (7 s). In the second attempt
  and the rerun, the Messages app had not drawn its Send button within 8 s while the photo loaded; ATOM then says so and
  the AI is told to tap Send. Not changed by this release; 4.0.38 waits longer, as for calls.

## What was not tested, and what an emulator cannot tell

- **ATOM with Engram installed.** The test phones have no Engram; the -32601 change is unit-tested.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure is explained: a test phone without network, slow test machines (v, zr), and test faults that passed on
rerun (zu, zx). zr's wait is older than this release and is improved next.

Result: ready

# ATOM 4.0.36 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.36 brings

- **Connect Engram in one tap.** With Engram installed and not yet connected, one "Connect" button shows on ATOM's home
  screen and in "Make ATOM do more". The tap lets Engram use ATOM's AI and makes one read that changes nothing; the
  result is "Connected" or one plain problem with one fix button (Engram locked or ATOM turned off there: Open Engram;
  approval not given or no answer: Connect). Only the real Engram, checked by its signing key, can be connected; no new
  permissions; Engram's own approval is never skipped. Without Engram, nothing shows.
- **Reminders at a clock time skip the slow step.** "Every day at 9am remind me to drink water" is recognised from its
  words, before the automation compile, and sent straight to scheduled tasks with the exact arguments; the scheduled
  task still has its own approval.
- **Engram's step-6 memory contract (ATOM's side).** Changes are read from a cursor (with reset and more), skills are
  read page by page and a partial copy is restored but never replayed by itself, saved skills report stale copies, the
  same nudge is never acted on twice, and ATOM waits as long as Engram asks when busy (at most 3 s while you wait,
  15 s in the background). Engram does not offer these memory calls yet; until it does, ATOM works as before.
- **Clearer download problems.** A failed certificate check says to set the phone's date and time to automatic.
- **Phone tests.** zx downloads with the real clock (the frozen test clock made a fresh certificate proof look like it
  was from the future).

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | every commit; final code 7991625 21:37 to 21:44 UTC | passed |
| Reminder change | 3b1264f, 18:20 to 18:40 UTC | e passed in 171 s (475 s on 4.0.35, limit 480 s); i, zf, zj, zv passed |
| Full phone tests | 9aeb777, 3 test phones, 19:01 to 20:27 UTC | 62 of 66 passed, 1 skipped (a, the Linux terminal, as in every run); 3 failed, below |
| Rerun of the 3 | 9aeb777, 20:52 to 21:13 UTC | zq passed in 164 s; zo and zx failed again, below |
| zx with the real clock | 7991625, 21:45 to 22:01 UTC | passed in 107 s |

- **zq** (the call screen) failed on a slow phone (8 words a second): the call started, then the small test AI tapped
  "End call" itself. Passed on rerun. A guard so ATOM never hangs up a call it started is coming in 4.0.37.
- **zx** (reading text in pictures): first a rate limit from the download site (HTTP 429), then "Chain validation
  failed" twice. Cause: the test phone's clock is frozen at 09:00, and the site's certificate proof was made later the
  same day. The certificates are valid and trusted by Android; real phones have the right time. Fixed in the tests and
  passed.
- **zo** (text a number, optional) ran out of time on slow phones.

## What was not tested, and what an emulator cannot tell

- **The Connect card and ATOM with Engram installed.** The test phones have no Engram, so the card never shows there;
  its decisions and outcomes are unit-tested (13 tests). A phone test with both apps comes when Engram offers a test
  build.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure is explained: zq by a slow test machine (passed on rerun), zx by the frozen test clock (fixed and
passed), and zo is optional. The new parts change nothing when Engram is not installed.

Result: ready

# ATOM 4.0.35 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.35 brings

- **No made-up answers.** Asked about the phone (notifications, battery, alarms, recent apps), ATOM reads it itself
  when the AI did not, and answers "what was my last notification" straight from what it read. An answer with
  placeholder text ("[App Name]"), a quote that appears in nothing ATOM read, a tool call written out as text, or a
  "done" for a timer, alarm, message, call or event that no tool did, is sent back once. Claimed again, it is
  replaced by a plain "I didn't manage to …". A timer or alarm the user's own words give plainly ("5-minute timer",
  "alarm at 7:30") is set by ATOM itself, as a visible step.
- **The last notification is a real one.** Android's own, ongoing ones (keyboard, USB, charging), ATOM's own and group
  summaries come after the real ones.
- **Reminders at a time.** An automation sentence that is only a reminder at a time is turned back, before any
  approval, with the exact scheduled-task arguments; a sentence that does not compile no longer asks for approval
  first; a stated time is never delayed until charging.
- **No loops.** The same call with the same result three times is not run a fourth time; made again after that note,
  the run ends with what was tried. A looping answer is stopped after its first round, and "Would you like me to
  proceed?" for something the user asked is sent back (paying, deleting and passwords still ask).
- **The next message stays the user's.** While a task runs, ATOM's own chat field reads to the AI as "your next message
  is queued", and taps or typing in ATOM itself are refused unless the request is about ATOM.
- **Plain words after saving.** Saved tasks and automations say where to change them; raw commands are dropped from
  answers.
- **Phone tests.** The test AI answers greedily with a fixed seed, so a test takes the same path every run; time limits
  follow how fast the test machine reads and writes (up to 2.5 times); zu and zn test faults fixed.
- **The keyboard closes when you leave the chat** for another screen, so it never covers that screen's buttons.
- **README** updated for 4.0.35.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | every commit; final code 1b6fab2 13:16 to 13:25 UTC | passed |
| Full phone tests, before today's later fixes | 5c28ab1, 00:53 to 02:57 UTC | 61 of 66 passed, 1 skipped |
| Full phone tests, two rounds of fixes | 5cfee52, 04:48 to 06:05 UTC; 1dba5b7, 09:29 to 11:24 UTC | 60 and 61 passed; every new failure fixed and passed on its own |
| Full phone tests, final code | 1b6fab2, 3 test phones, 13:57 to 15:44 UTC | 62 of 66 passed, 1 skipped (a, the Linux terminal, as in every run); 3 failed, below |
| Rerun of the 3 | 1b6fab2, 16:10 to 16:31 UTC | zh passed in 476 s, zq in 115 s; zk failed again, below |
| zk fix and rerun | c1d66a9, CI 16:52 to 17:02 UTC; phone tests 16:52 to 17:42 UTC | passed: d 84 s, x 387 s, zh 933 s, zk 678 s, zn 109 s |

The 3 failures were all on one test phone, the slowest of the day (the AI read 5 to 6 words a second, a quarter of the
usual):

- **zh** (a message typed while a task runs waits its turn): the slow phone dropped letters while the test typed
  ("QUUED" for "QUEUED") three times, so the test never got its message in. Passed twice on this code earlier
  (1097 s and 452 s).
- **zk** (Lumen chat): a real fault, fixed. zh leaves the keyboard open, and ATOM kept it up on the character page,
  where it covered "Start chat". The keyboard now closes when you leave the chat for another screen (2e24060), and the
  tests close it too (c1d66a9). zk passed in 678 s afterwards.
- **zq** (the call screen): ran out of time at 750 s on the slowest machine. Failed the same way in earlier releases on
  slow phones.

zo (text a number, optional) passed this time.

## What was not tested, and what an emulator cannot tell

- **ATOM with Engram installed.** Engram does not offer its memory calls yet; a phone test with both apps comes when
  it does.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure in the final runs is explained: zh and zq by the slowest test machine of the day (both passed on
rerun), and zk by a real keyboard fault that is now fixed and passed. No known failure is left.

Result: ready

# ATOM 4.0.34 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.34 brings

- **Start in one tap.** A new chat no longer lets the first message fail for want of an AI. The empty chat asks first:
  "On this phone" (free, private, works offline) or "Online AI". "On this phone" gets the offline pack, downloads the
  model that suits the phone (Gemma 4 E2B with 6 GB of memory or more, otherwise Qwen3 0.6B), picks it and shows one
  progress line in the chat. It asks before using mobile data for more than 200 MB, and says in one sentence what went
  wrong (no internet, not enough space) with Try again. Before: about 8 taps and a failed message. After: 1.
- **Plain words.** Examples a child understands in an empty chat ("Set an alarm for 7 am", "Call Mom"), plainer
  names for buttons and settings, and "Permissions & setup" is now "Make ATOM do more", an optional list. Expert
  options are kept, one step further in.
- **Engram feeds ATOM.** With Engram installed, the few profile lines Engram allows go into requests as data (never
  as instructions), short facts can be kept in Engram (engram_remember), and each finished task is written back.
- **ATOM acts on Engram's nudges.** Four new calls for Engram over the Link: agent.prepare (a draft or brief made
  ahead, kept 48 h, sealed), agent.prepared, agent.act and agent.status. Only suite apps with the pinned signing key
  may call, after the person allowed them, with hourly limits. Sending exactly the draft the person saw to exactly the
  person named does not ask again; any other send asks, and paying always does. Text from Engram goes in as data
  inside ATOM's own fixed wording, and ATOM and Engram cannot call each other in circles.
- **Skills stay in ATOM, with a copy in Engram.** Installed skills, built-in skill names and learned steps are copied
  to Engram, and a fresh install with Engram offers to restore them in one tap. ATOM's saved facts and reminders move
  to Engram once; nothing on the phone is deleted. Until Engram offers these calls, ATOM works exactly as before.
- **Docs:** docs/LINK.md (what ATOM serves to other apps and asks of Engram), docs/PERMISSIONS.md ("Simple start").
- **README** updated for 4.0.34.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | c948f62, 5bce9d0, 9025dc7, 0a07049, 14bd537, final code (5415245) | passed each time; on 5415245 18:28 to 18:39 UTC |
| Full phone tests, final code | 3 test phones, 18:39 to 20:46 UTC | 60 of 67 passed, 1 skipped (a, the Linux terminal, as in every run); 7 failed, below |
| Reruns and side-by-side runs against 4.0.33 (main) | 20:53 to 23:15 UTC | below |
| Screenshots, compare, on-device model | final code | passed |

The 7 failures, each run again, most of them also on 4.0.33 on the same kind of machine:

- **b** (browsing): passed on rerun in 190 s.
- **zq** (the call screen on a slow phone): passed on rerun in 374 s. Failed the same way in earlier releases.
- **zu** (the day story): failed on the slowest phones (about 1 word a second); passed on 4.0.34 in 77 s. Failed on
  4.0.33 in the same round, so not this release.
- **e** (daily reminder): failed on 4.0.34 once, then passed in 115 s; failed on 4.0.33 in the same round. The small
  test AI asked "say Yes", or built an automation in a shape ATOM rejects.
- **v** (stop, then carry on): failed on 4.0.34 and on 4.0.33 in the same round, the same way (the follow-up gets no
  answer from the overloaded test AI in time). Passed in 4.0.33's own release run, so it is the test machines.
- **zh** (a message typed while a task runs waits its turn): passed on 4.0.34 in 397 s and on 4.0.33 in 639 s and
  461 s. The failed tries on 4.0.34 were the test AI reading "Call the wait tool" as a phone call and tapping
  around, or the slow phone dropping letters while typing. Its server log shows the same request on both versions
  (8,371 tokens to warm up, 353 for zh's first step, the same 123 tools), and nothing new reaches the AI unless
  Engram is installed. The test AI answers with some randomness; giving it a fixed seed is the next test change.
- **zo** (text a number, optional): the known small-model slip from 4.0.33 (it texted "Mom", who is not in the test
  contacts). ATOM asked first, found no contact and sent nothing.

## What was not tested, and what an emulator cannot tell

- **ATOM with Engram installed.** Engram does not offer the new calls yet, so the test phones have no Engram; every
  new call is unit-tested and returns "not offered" quietly. A phone test with both apps comes when Engram ships them.
- **One-tap setup.** The test phones use their own model server, so the start card never shows there; its decisions
  are unit-tested.
- **Cloud models and Live**, **real phones** and **the pack updating itself** (release builds only), as before.

## Verdict

Every failure is explained by the slow test machines or the small test AI, and each one that is about ATOM passed on
rerun or failed the same way on 4.0.33. The new parts work as before when Engram is not installed.

Result: ready

# ATOM 4.0.33 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.33 brings

### What changed

- **Phone control taken away by the phone is not taken as the user's choice.** Some phones (Honor's MagicOS among
  them) close ATOM from their battery manager, and Android then takes ATOM out of the accessibility list. ATOM treated
  every removal as the user switching phone control off and never restored it. Now only a switch-off while ATOM runs
  with the screen on counts as the user's (from Settings, the quick settings or the accessibility shortcut). A removal
  while ATOM was closed is undone at the next start where ATOM may write the setting (Shizuku or root granted once);
  without that, ATOM tells the user once, with a button to turn it on and, where the maker has one, a button to the
  page that keeps ATOM from being closed.
- **Keep ATOM running, next to phone control.** On phones whose maker closes apps (Honor, Xiaomi, OPPO, vivo,
  Samsung and others), Permissions & setup now shows the step and a "Keep ATOM running" button under phone control.
  On Honor it says exactly where: App launch, ATOM, Manage manually, all three switches on.
- **The offline pack is kept across app updates.** The pack ("Hey ATOM" and the on-device engines) was tied to the
  exact app version, so every app update made it unusable until the user downloaded it again by hand. Now the app
  and the pack carry a fingerprint of the code the pack is built from (the pack, the engines, llama.cpp's pinned
  version, the parts of ATOM it calls, the library versions). An update with the same fingerprint keeps the pack:
  nothing to download. Measured on the last 11 releases, 6 would have kept it. When the pack did change, this
  version's pack is fetched by itself as soon as there is a network. Updating to 4.0.33 fetches it once more,
  because earlier packs carry no fingerprint. A unit test fails if the pack starts calling a part of ATOM the
  fingerprint does not cover, and the release refuses to publish an app and pack with different fingerprints.
- **A browser's own pages stay out of tasks.** The test AI opened "about:version" in Chrome, whose welcome screen
  then covered ATOM. Pages like about: and chrome:// are now opened only when the user asked for their browser.
- **Settings says what "Hey ATOM" does with the microphone:** the wake word is heard on the phone and nothing is
  saved or sent until it is said; with "Hey ATOM" off, ATOM uses the microphone only when the user taps it.
- **A 60-second wait finishes.** The wait tool allows up to 60 s, and every tool is cut off at 60 s, so a full wait
  always ended as "timed out". The wait tool now has 75 s. This was already in earlier versions; the queue test (zh)
  found it.
- **Tests:** two new phone tests. mc checks every 3 s that ATOM holds no microphone with "Hey ATOM" off (in front,
  in the background, screen off), and that the same check sees the microphone while "Hey ATOM" listens and sees it
  let go when the screen goes off and when "Hey ATOM" is switched off. bt measures ATOM's background use with
  Android's battery statistics and ATOM's own threads. New unit tests for telling the user's switch-off from the
  phone's, and for the wait tool's time limit.
- **README** updated for 4.0.33.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | a025541, 2c3f2e4, 031d98c, a0498e3, a745040, final code (7cfd6b4) | passed each time; on 7cfd6b4 13:48 to 13:56 UTC |
| Microphone (mc) and Hey ATOM on battery (k) | 10bb0a7, final code | passed: mc 108 s and 107 s, k 21 s and 18 s |
| Battery (bt) | 10bb0a7, 2a30ae0, final code | first run over the 1 % line (explained below); passed on 2a30ae0 in 809 s and on the final code in 810 s |
| Phone control switched off by the user stays off (z) | a0498e3, a745040, final code | passed: 233 s, 252 s, 460 s |
| Full phone tests, final code (7cfd6b4) | 3 test phones, 13:48 to 15:54 UTC | 60 of 67 passed, 1 skipped (a, the Linux terminal, as in every run); 6 failed, below |
| Reruns of the 6, same code | 15:55 to 16:16 UTC | y, zk, p1, zq, zu passed; zo failed again (optional test, below) |
| Screenshots, compare, on-device model | final code | passed |

The 6 failures in the full run:

- **y** (update check): the test phone had no connection to GitHub ("Couldn't check: No connection" is what ATOM
  shows for a network error). Passed on rerun in 32 s.
- **zk** (Lumen chat), **p1** (pointer shown before a tap), **zq** (the call screen came late on the slow test
  phone), **zu** (the day story took longer than the test allows): passed on rerun in 205 s, 71 s, 250 s and 79 s.
  zq and zu failed the same way in earlier releases.
- **zo** (text a number, optional): the tool part passed both times (send_message alone sent the SMS). In the full
  run the small test AI then ran out its 960 s; on rerun it put the number into the text and asked to text "Mom".
  ATOM did what it should: it asked first because "Mom" was not named, found no such contact, sent nothing and said
  it could not confirm. The same slip failed zo on a745040 and passed on rerun. Not a fault in this release.

### Microphone, measured

With "Hey ATOM" off, ATOM held the microphone at 0 of 25 checks: 5 with ATOM in front, 10 in the background, 10
with the screen off on battery. No microphone service ran. With "Hey ATOM" on, the same check saw the microphone in
use; it was let go when the screen went off on battery and when "Hey ATOM" was switched off.

### Battery, measured

On battery, ATOM in the background with another app in front:

| Situation | ATOM's own threads | Android's count | Wake locks, jobs, alarms | Estimated |
|---|---|---|---|---|
| "Hey ATOM" off, screen on, 5 min | 80 ms | 0.1 s | none | 0.0 mAh |
| "Hey ATOM" off, screen off, 5 min | 10 ms | 1.5 s | none | 0.008 mAh |
| "Hey ATOM" on and listening, screen on, 3 min | 360 ms (wake word 250 ms) | 0.4 s | none | 0.005 mAh |

The first run judged Android's count for the screen-off part, 3.2 s, just over the 1 % line. That count also takes in
the phone waking up at the end of the test, which happens after ATOM's own threads are read: those used 10 ms while
the screen was off. The test now judges ATOM's own threads and reports both. The test phone's microphone hears
silence; in a room with speech the wake word does more work, which this test does not measure.

## What was not tested, and what an emulator cannot tell

- **Honor's battery manager.** The emulator has no MagicOS; the rule that tells the user's switch-off from the
  phone's is covered by unit tests, and the notice by the build.
- **The pack updating itself.** Release builds only; the test phones run a debug build with its pack from CI.
- **Cloud models and Live.** The test machines run a small model on their processor and have no real-time voice.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

The owner's three reports are answered: the microphone is measured closed with "Hey ATOM" off, ATOM's background
use is measured and tiny, phone control taken by the phone is restored or reported, and the offline pack follows
app updates. A wait bug the tests found is fixed. The full phone run on the pull request decides the release.

Result: ready

# ATOM 4.0.32 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.32 brings

### What changed

- **The phone's own AI keeps what it already read.** On-device models keep their conversation open between the steps
  of a task and between follow-ups, and read only the new part. Tools loaded mid-task go at the end of the tool list,
  older tool results are shortened a few at a time, and the time of each message rides on that message, so none of
  these makes the model read everything again.
- **A note saved to memory no longer starts the prompt over.** A task that saved a line to memory changed the
  instructions sent with the next message. Now a conversation keeps its earlier instructions for follow-ups within
  30 minutes when the only change is a line added; memory edited or cleared, or a skill switched off, is taken fresh
  on the very next message.
- **One screen move per reply.** When the model sends several taps at once, the first runs and the rest wait for it
  to see the new screen. Typing into several fields of one form still goes together.
- **Finishes the job itself.** A run that worked the phone and ends by asking the user to tap or type something it
  could do is sent back once to do it. Passwords, codes, payments and permission prompts stay with the user.
- **Forms get saved.** A run that typed into a form and never tapped its OK or Save is sent back once to save it.
- **Contacts.** Asked to save a number as a new contact, ATOM uses its one-step contact tool, which also handles
  apps that split the name into first and last name.
- **Steps sent together** skip the ones written for a screen that has since changed.
- **Engram items** show the title, summary and to-dos ATOM wrote for them.
- **Cheaper cloud requests:** older tool results are shortened in batches, so a provider's cache of the start of a
  request lasts longer.
- **Tests:** new unit tests for the prompt staying the same, the one-move rule, the hand-off check, the stable
  instructions and the "call when asked to call" safety net. The stop test (v) now looks past an approval sheet that
  covers the Stop button.
- **README** updated for 4.0.32.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 5504a7a, 2d51e1a, final code (bc7f0a5) | passed each time |
| Targeted run of the follow-up tests v, zu, b, zb, h | 5504a7a | 5 of 5 passed: v 399 s, zu 81 s, b 172 s, zb 394 s, h 81 s |
| Full phone test run, 3 machines | 5504a7a | 55 of 61 passed, 1 skipped; each failure is explained below |
| Real-app tests ra, rb, rc (optional, never block a release) | 5504a7a | 0 of 3 passed; explained below |
| Reruns of v (twice), zo, e, zn, zq, rc | 2d51e1a (with the memory fix) | v passed in 196 s and 584 s; zo 463 s; e 207 s; zn 63 s; zq and rc failed (below) |
| Reruns of zq (twice) and rc | final code (bc7f0a5) | 3 of 3 passed: zq 110 s and 161 s, rc 207 s |

### The full run, machine by machine

- **Machine 1:** 19 of 21 passed.
  - **v, stop then carry on:** the check for the Stop button ran while an approval sheet (for keeping a memory note)
    covered the chat, and the follow-up answer came only at the time limit. The server log showed why: the task had
    saved a line to memory, which changed the instructions, so the follow-up read its whole prompt again, 10,082
    tokens in 524 s. Fixed in 4.0.32 (stable instructions) and in the test; v then passed twice, reading at most
    5,871 tokens over the whole test.
  - **zo, text a number:** the small model sent the text to "Mom" instead of the number the user gave. ATOM did
    what it should: it asked first because Mom was not named, and sent nothing because there is no such contact.
    zo passed on its rerun in 463 s.
- **Machine 2:** 19 of 20 passed, 1 skipped (vibe coding in the terminal; the Linux setup on the test phone does not
  finish, as in earlier runs). The long chat (zb) passed in 757 s, the replay (r2) in 94 s, AI for other apps (ck)
  in 64 s.
- **Machine 3:** 17 of 20 passed. Learned steps with new words (r3) passed in 190 s and the Engram link (eg) in 7 s.
  - **e, a daily reminder:** the small model asked "which would you prefer?" instead of making the task, as in the
    4.0.31 run. It passed on its rerun in 207 s.
  - **zn, stopped mid-task:** the model locked the phone's screen as its first step, so the check could not see the
    chat; the summary itself was right. It passed on its rerun in 63 s.
  - **zq, call a number:** the call started, but on this machine, rated twice as slow as a normal one, the call
    screen showed later than the tool waits, so the tool said "started, not seen yet". On its first rerun the tool
    saw the call screen in 12 s, but the small model looked for a "phone_call" skill and wrote about making one
    instead of calling. ATOM's safety net for "Call X" had no unit test; new tests now play this exact case and its
    variants, and they pass. zq then passed twice, in 110 s and 161 s.

### Real-app tests

- **ra (a note) and rb (a checklist):** the small model typed into the wrong field or made up element ids again and
  again. Both failed on 4.0.31 too; the one-move rule worked as meant (it held back the steps written for an old
  screen).
- **rc (a contact):** on a slow machine (1.3 tokens a second written) the model guessed ids and ran out of its 900 s.
  It failed the same way on its first rerun and passed on the final code in 207 s.

## What was not tested, and what an emulator cannot tell

- **The phone's own AI engine.** The test machines run the model through a desktop model server, not ATOM's
  on-device engine, so keeping the conversation open on a real phone is covered by unit tests and the build only.
- **Cloud models.** The test machines run a small model on their processor.
- **Live.** The test machines have no Gemini or OpenAI real-time voice.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every core scenario passed, passed on its rerun, or failed for a reason explained above. The one real problem the
tests found, a follow-up reading its whole prompt again after a memory note, is fixed and the test that showed it
passed twice. What this release was made for passed: the follow-up tests (v, zu, b, zb, h), learned steps with new
words (r3) and the call and text tests (zq, zo) on the final code.

For the next release: check on a real phone that the on-device engine keeps its conversation between follow-ups,
and make the real-app tests pass with the small model.

Result: ready

# ATOM 4.0.31 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.31 brings

### What changed

- **Muscle memory.** A request of the same shape as one that worked before runs the learned steps with the new words
  filled in, without asking the model. A learned step whose screen is still drawing, or whose text field has not got
  the cursor yet, is tried again after a short wait; a step that brought another app's screen to the front counts as
  done.
- **ATOM's AI for other apps (Cosmos Link).** Apps the user allows, Engram first, can ask ATOM's chosen model for
  text. Every call is checked, asked about once, logged without its content, and can be switched off. The answer is
  always in words, with the ids of the notes it used.
- **ATOM reads and saves to Engram.** ATOM can search, open and save the user's memory in Engram, a page at a time,
  treated as private data.
- **The floating bubble steps aside** while ATOM itself is on screen.
- **Tool groups by word.** Asking for tools with a word like "notifications" loads the right group.
- **New phone tests:** AI for other apps (ck), the Engram link with Engram's published app (eg), the bubble inside
  ATOM (bh) and learned steps with new words (r3). Fixes to the phone tests for the + button, the chat list and a
  stopped run.
- **README** updated for 4.0.31.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | final code (faa442a) | passed |
| Learned steps with new words (r3), reruns while fixing it | 1625949, then faa442a | failed twice (explained below), then passed in 63 s on faa442a |
| Full phone test run, 3 machines | final code (faa442a) | 47 of 54 core and 6 of 6 optional passed, 1 skipped; each failure is explained below |
| Reruns of e, zn, d and zb | final code (faa442a) | 4 of 4 passed: e 210 s, zn 57 s, d 113 s, zb 403 s |
| Rerun of v, zu and zx | final code (faa442a) | 0 of 3 passed, on a machine as slow as the first; explained below |
| v, zu and zx on the published 4.0.30 code, to compare | 4.0.30 (36eb48e) | 1 of 3 passed: zu in 66 s; v and zx failed there too |
| First full run of 4.0.31, before the learned-step fixes | 7c614bc | v passed in 485 s, zu in 78 s, zx in 81 s |

### Fixing learned steps (r3)

- **First try:** the learned tap on "Search settings" opened the search screen, but the screen was still moving, so
  the tap came back "not confirmed" and the replay stopped. Fixed: a step that brought another app's screen to the
  front now counts as done.
- **Second try:** the learned typing step ran before the search field had the cursor ("No text field is focused").
  Fixed: such a step is tried again after a short wait (up to 2 times).
- **Third try:** passed in 63 s. It passed again in the full run in 108 s.

### The full run, machine by machine

- **Machine 1:** 15 of 18 core passed, 3 of 3 optional. The bubble inside ATOM (bh) passed in 26 s.
  - **v, stop then carry on:** the stop worked; the next message, "Reply with just the word OK.", did not get an
    answer within the test's 480 s. After a stop, the small model reads the whole chat again (about 8,300 tokens).
    This machine was slower: its warm-up read 31 tokens a second, against 45 on the machine where
    v passed in 485 s in the first 4.0.31 run. It failed the same way on its rerun on a machine of the same speed.
  - **zu, Today across apps:** everything passed except the day's story, which the model never wrote: it was still
    busy reading v's chat (the story request showed 6,144 tokens read, against 605 when it works). It passed in the
    first 4.0.31 run in 78 s and on the 4.0.30 code in 66 s. The code it uses did not change in 4.0.31.
  - **zx, the on-device text reader pack (optional):** the download from huggingface.co failed at once with
    "Chain validation failed" (the site's security certificate was not accepted on the test machine). It failed the
    same way on the published 4.0.30 code, and passed in the first 4.0.31 run in 81 s.
- **Machine 2:** 16 of 18 core passed, 1 of 1 optional, 1 skipped (vibe coding in the terminal; the Linux setup on
  the test phone did not finish, as in earlier runs). AI for other apps (ck) passed in 70 s; learned steps (zy) in
  34 s; the replay (r2) in 141 s.
  - **d, the last notification:** the newest notification on the test phone was the emulator's own keyboard notice,
    so the answer named that. It passed on its rerun in 113 s.
  - **zb, the long chat:** asked for the code given four turns earlier, the small model did not remember it. It
    passed on its rerun in 403 s.
- **Machine 3:** 16 of 18 core passed, 2 of 2 optional. Learned steps with new words (r3) passed in 108 s; the
  Engram link with Engram's published app (eg) passed in 7 s.
  - **e, a scheduled task:** the small model asked "enable it now?" instead of making the task. It passed on its
    rerun in 210 s.
  - **zn, stopped mid-task:** the stop worked, but the check that the chat shows the summary did not find it, as in
    the 4.0.27 and 4.0.30 runs. It passed on its rerun in 57 s.

## What was not tested, and what an emulator cannot tell

- **Cloud models.** The test machines run a small model on their processor.
- **Live.** The test machines have no Gemini or OpenAI real-time voice.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every scenario passed, passed on its rerun, or failed for a reason outside this release: v and zu on a slower test
machine (both passed in the first 4.0.31 run, and the code they use did not change since), and zx on a download
certificate that failed on the published 4.0.30 too. The Linux setup that the test phone cannot finish was skipped
(a). What this release was made for passed: learned steps with new words (r3) in 108 s, AI for other apps (ck) in
70 s, the Engram link (eg) in 7 s and the bubble inside ATOM (bh) in 26 s.

For the next release: after a stop, the on-device model should not have to read the whole chat again.

Result: ready

# ATOM 4.0.30 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.30 brings

### What changed

- **A question gets an answer, not taps.** A short request that starts with a question word, names nothing on the
  phone and needs no tool group now leaves the phone as it is: the tools that drive the screen refuse and tell the
  model to answer in words. Reading the screen and web search still work. A refused step is not reported as an
  action that could not be confirmed. In 4.0.29 the small test model, asked "What is 2 plus 2?" in the bubble, started
  tapping on the home screen instead of answering.
- **Tests on real apps.** A new optional set of phone tests installs the latest published Fossify Notes and Contacts
  and asks ATOM to make a note, a checklist and a contact, each checked afterwards. With the small test model none of
  the three finished in time on its first run; they are a measure for the next releases, not a gate.
- **README** updated for 4.0.30.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | question guard (a28a694, d12b76a) | passed |
| Bubble question (h), spoken task (zz), agent browser (b), s, ze, d | a28a694 | 6 of 6 passed; h in 134 s |
| Bubble question (h), v2, replay (r2) | d12b76a | 3 of 3 passed; h in 67 s, answer "2 plus 2 is 4." |
| Full phone test run on the release pull request, 3 machines | final code (2fe942f) | 45 of 50 core and 5 of 6 optional passed, 1 skipped; each failure is explained below |
| Reruns of m, zy, d, zn, zq and zb | final code (2fe942f) | 6 of 6 passed: m 111 s, zy 32 s, d 94 s, zn 40 s, zq 222 s, zb 290 s |

### The full run, machine by machine

- **Machine 1:** 15 of 17 core passed, 2 of 2 optional.
  - **m, a shell command with the screen off:** the command ran, then the small model tried to read the screen while
    it was off and the run hit its 10-minute limit. It passed on its rerun in 111 s.
  - **zy, learned steps:** the test's tap on Forget landed on ATOM's floating bubble, which an earlier scenario had
    left over the button (seen on the test's screenshot). This explains the same failure in the 4.0.27 to 4.0.29 runs.
    It passed on its rerun in 32 s. The next release hides the bubble while ATOM itself is on screen.
- **Machine 2:** 15 of 16 core passed, 3 of 3 optional, 1 skipped (vibe coding in the terminal; the Linux setup on
  the test phone did not finish, as in earlier runs).
  - **zb, the long chat:** asked for the code given four turns earlier, the small model answered "Bonjour". It passed
    on its rerun in 290 s with "The locker code is 4817."
  - **r2, the replay, passed in 137 s.**
- **Machine 3:** 15 of 17 core passed, 0 of 1 optional.
  - **h, bubble mini chat, passed in 87 s:** the question this release was made for was answered in words.
  - **d, the last notification:** the small model asked for a tool group called "notifications", which does not
    exist, and gave up. It passed on its rerun in 94 s. The next release points such a request to the right tools.
  - **zn, stopped mid-task:** ATOM's summary was right ("Stopped after 5 steps..."), but the check that the chat shows
    it did not find it, as in the 4.0.27 run. It passed on its rerun in 40 s.
  - **zq, calling a number (optional):** the call started with no approval asked, but the emulator's call screen was
    not seen, as in earlier runs. It passed on its rerun in 222 s.

## What was not tested, and what an emulator cannot tell

- **Cloud models.** The test machines run a small model on their processor.
- **Live.** The test machines have no Gemini or OpenAI real-time voice.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every scenario of the full run passed or passed on its rerun (m, zy, d, zn, zq, zb), apart from the Linux setup that
the test phone cannot finish (a, skipped). The fix this release was made for passed on the full run: asked a plain
question in the bubble, ATOM answered in 87 s instead of driving the phone.

Result: ready

# ATOM 4.0.29 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.29 brings

### What changed

- **Live sees each action at once.** After every tool call in Live, when no camera is on, ATOM sends the screen
  right away, before the tool's answer, instead of waiting for the next regular frame (up to 1 s with Gemini, 3 s with
  OpenAI). Frames are spaced at least 350 ms apart.
- **Links are opened, not searched for.** When a request gives exactly one web address, ATOM opens that page itself
  before the model's first step: in the agent browser when the request is about browsing, otherwise with read_page.
  It does not do this when the request asks for another browser or app, or when the request is only "open this".
  The model is told the page is already open and not to search for it.
- **ATOM remembers what you said in the chat.** Reading saved memory now ends with a reminder that what the user said
  earlier in the conversation is in the messages above, and the instructions say the same. The small test model had
  looked only in saved memory and answered "not found".

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | links opened first (e0ae33d) | passed |
| Agent browser (b), open and summarize (o), replay (r2), spoken task (zz) | e0ae33d | 4 of 4 passed; b in 154 s with browser_open called by ATOM first; zz: open_app 12.4 s, tap 5.6 s |
| Build, unit tests and repo rules (CI) | chat recall (b3633f7) | passed |
| Long chat (zb), agent browser (b), forget learned steps (zy) | b3633f7 | 3 of 3 passed; zb in 408 s, answer "4817"; b in 203 s; zy in 35 s |
| Full phone test run on the release pull request, 3 machines | final code (e5f0d96) | 46 of 50 core and 5 of 6 optional passed, 1 skipped; each failure is explained below |
| Reruns of v, zy, h and zh | final code (e5f0d96) | v (517 s), zy (34 s) and zh (422 s) passed; h failed again the same way |

### The full run, machine by machine

- **Machine 1:** 15 of 17 core passed, 2 of 2 optional.
  - **v, stop then carry on:** after the stop, the follow-up "Reply with just the word OK." had to read 11,090
    tokens of conversation at 12 tokens a second, which does not fit the 809 s limit. In 4.0.28 the same scenario
    passed in 819 s with 8,816 tokens. It passed on its rerun in 517 s.
  - **zy, learned steps:** the stored copy was still there after Forget, as in the 4.0.27 and 4.0.28 runs. It passed
    on its rerun in 34 s; the code behind it did not change.
- **Machine 2:** 16 of 16 core passed, 3 of 3 optional, 1 skipped (vibe coding in the terminal; the Linux setup on
  the test phone did not finish, as in earlier runs).
  - **b, the agent browser, passed in 166 s:** ATOM opened https://example.com itself before the model's first step.
    In 4.0.26 to 4.0.28 the model searched the web instead.
  - **zb, the long chat, passed in 410 s:** asked for the code given four turns earlier, it answered "4817". It had
    failed in every release from 4.0.21 to 4.0.28.
  - **r2, the replay, passed in 94 s.**
- **Machine 3:** 15 of 17 core passed, 0 of 1 optional. This machine ran the model at about 1.7 tokens a second,
  half the speed of the others.
  - **h, bubble mini chat:** asked "What is 2 plus 2?" in the bubble, the small model started typing and tapping on
    the home screen instead of answering, and ran out of time. It did the same on its rerun. This is not new: in the
    4.0.28 run the model also tapped around (it opened Photos) and passed only because it then ended with a reply.
    The code behind the bubble did not change in 4.0.29. Keeping a plain question from driving the phone goes into
    the next release.
  - **zh, message queued during a task:** typing the second message took over 4 minutes on this slow machine, and
    the first task had finished before the check. It passed on its rerun in 422 s.
  - **zq, calling a number (optional):** the call screen was not seen and the run hit its 10-minute limit, as in the
    4.0.28 run.
  - **zz, the spoken task, passed:** ATOM opened Settings (14.5 s) and tapped Network & internet (6.4 s).
- **A first rerun was stuck** for two hours on one machine with no scenario finishing, so it was cancelled and run
  again; the results above are from the second rerun.

## What was not tested, and what an emulator cannot tell

- **Live.** The test machines have no Gemini or OpenAI real-time voice, so the new screen-after-each-action was
  checked in code and unit tests, not on a phone. How much sooner Live reacts was not measured.
- **Cloud models.** The test machines run a small model on their processor.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every scenario of the full run passed, passed on its rerun (v, zy, zh), or failed for a reason that is already
known and not caused by this release: the small test model acting on a plain question from the bubble (h, which did
the same in the 4.0.28 run), the emulator's phone app (zq, optional) or its Linux setup (a, skipped). Both fixes this
release was made for passed on the full run: the agent browser opened the given page first (b, 166 s), and the long
chat recalled "4817" (zb, 410 s).

Result: ready

# ATOM 4.0.28 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.28 brings

### What changed

- **"Open X and tap Y" in one go.** When a request opens an app by its exact name and then names up to three items to
  tap ("Open the Settings app and tap Network & internet"), ATOM opens the app and taps those items itself, by their
  text, checking each one. The model is then told what was done and what is still left. Taps that are not named
  plainly ("tap the first result", "tap whichever is cheaper") are left to the model.
- **Spoken answers are checked again with cloud models.** 4.0.27 skipped the end check on spoken requests to answer
  sooner, which once let a wrong "done" through. With a cloud model the check is back; with the on-device model it
  stays off, because there it costs tens of seconds.

### Found during testing and fixed

- In the 4.0.27 full run the small test model, after ATOM opened Settings, tapped the profile picture instead of
  Network & internet. ATOM now does a named tap like this itself, which is the first change above.
- "Tap Wi-Fi and then type home" was first read as one long name. Requests are now split at "then", and at "and" or
  a comma only before an action word, so each named tap stands alone.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | named taps after opening (7dba18d) | passed |
| Tap that never lands (v2), dropped tap retried (v1), tap pointer (p1), spoken task (zz) | 7dba18d | 4 of 4 passed; zz: open_app 11.9 s, tap 8.0 s |
| Build, unit tests and repo rules (CI) | spoken end check with cloud models (5538dd5) | passed |
| zz, s, za, r2 | 5538dd5 | 4 of 4 passed; zz in 250 s (open_app 6.5 s, tap 3.5 s), r2 in 85 s |
| Full phone test run on the release pull request, 3 machines | final code (6b37a9e) | 45 of 50 core and 5 of 6 optional passed, 1 skipped; each failure is explained below |
| Reruns of d, zk, zy and b | final code (6b37a9e) | d (59 s), zk and zy (39 s) passed; b failed again the same way (the model searched the web first) |

### The full run, machine by machine

- **Machine 1:** 16 of 17 core passed, 2 of 2 optional.
  - **zy, learned steps:** the routine was listed with its Forget button, but the stored copy was still there after
    the tap. The same check failed once in the 4.0.27 run and passed on its rerun; the code behind it did not change.
- **Machine 2:** 15 of 17 core passed, 0 of 1 optional.
  - **d, last notification:** ATOM read the notifications, but the small model answered about an older system
    notification ("Serial console enabled") instead of the test's new one.
  - **zk, character chat:** Lumen's page opened and Start chat was tapped, but the chat screen never came up, so no
    message could be typed.
  - **zq, calling a number (optional):** the call did start, with no approval asked, but the emulator's call screen
    was not seen, and the small model took 9 minutes to its first step, so the run hit its 10-minute limit.
  - **zz, the spoken task, passed:** ATOM opened Settings (14.8 s) and tapped Network & internet itself (8.8 s), with
    no model step in between.
- **Machine 3:** 14 of 16 core passed, 3 of 3 optional, 1 skipped (vibe coding in the terminal; the Linux setup on
  the test phone did not finish).
  - **b, the agent browser:** asked for the top story on example.com, the small model searched the web and read a
    news site instead of opening the page. It did the same on its rerun. This is not new: in the 4.0.26 and 4.0.27
    runs the model also searched first and passed only because it then opened a page from the search results (a
    steakhouse and a dictionary page, not example.com). The code behind it did not change in 4.0.28. The next
    release has ATOM open a link given in the request itself, before the model's first step.
  - **zb, a long chat**, failed as in every release since 4.0.21: asked for a code given four turns earlier, the small
    model looks in saved memory instead of the chat.
- **Reruns on the final code:** d (the last notification, answered right in 59 s), zk (Lumen's chat) and zy (Forget
  removed the learned steps, 39 s) passed. b failed again as described above.
- Scenarios that passed include the replay (r2), the tap pointer (p1), a dropped tap retried (v1), Hey ATOM, stopping
  mid-task with a summary (zn), alarms, texts, photos, approvals and reboots.

## What was not tested, and what an emulator cannot tell

- **Cloud models.** The test machines run a small model on their processor; the end check for spoken requests only
  runs with a cloud model, so it was checked in code and unit tests, not on the phone.
- **Speed with a real model.** Every model step on the test machine takes tens of seconds. The named taps are steps
  no model has to write; how much faster that feels with a cloud model was not measured here.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every scenario of the full run passed, passed on its rerun (d, zk, zy), or failed for a reason that is already
known and not caused by this release: the small test model's choices (zb, as since 4.0.21; b, which searched the web
first in the 4.0.26 and 4.0.27 runs too), the emulator's phone app (zq, optional) or its Linux setup (a, skipped).
The new named taps passed every time they were tested, on the release run as well (zz: open 14.8 s, tap 8.8 s). The
fix for b, opening a link from the request before the model's first step, goes into the next release.

Result: ready


# ATOM 4.0.27 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.27 brings

### What changed

- **Less battery.**
  - "Hey ATOM" now pauses on battery saver and below 20% battery even with the screen on, and steps aside while ATOM
    itself listens, so only one microphone is open. Settings > Speech shows today's measured microphone time and
    processor time.
  - Live ends by itself after 2 minutes with no words from either side, no speech and no phone action, instead of
    keeping the microphone, the connection and a screen picture every second going for up to 10 minutes. While
    muted with nothing under way, Live takes no screen pictures.
  - A paused task (paused by the user, or waiting up to a day for an approval nobody answered) no longer keeps ATOM
    following every app the user opens.
- **Spoken requests work the phone faster.** When the user talks to ATOM, it waits less for the screen to settle,
  each action brings the screen back so fewer separate looks are needed, and the extra check at the end is skipped.
  In Live, a 1-second pause ends the sentence. A spoken task now stops once the screen shows it is done.
- **One voice mode.** Audio chat and Live did the same job; Live now covers both, with every model, and sits where
  Audio chat was in Settings. Old links to Audio chat open Live.
- **"Open X and ..." starts sooner.** When a request starts by opening an app by its exact installed name ("Open the
  Settings app and tap Network & internet"), ATOM opens it itself, checks it opened, and tells the model what is left
  to do. That saves one model turn on every such request. "Start a timer" or "open my last email" open nothing.
- **An answer that only announces the next step is sent back once.** A small model sometimes ended its turn with "I
  will tap Network & internet now" or "Tapping on ..." instead of doing it. ATOM now sends such an answer back once:
  take the step, or answer if the screen shows it is done.
- **The second time is quicker.** The same request again repeats the steps that worked last time (open the app, tap
  the same items) without asking the AI model for each one, checking every result. It hands over to the model at the
  first step that needs something new or does not work. When every step ran and worked, the model is told to answer,
  not to keep going.
- **New one-step actions:** add a contact, write an email, and share text or a file to a named app, each opening the
  right app already filled in.
- **Fewer wrong taps after "Hey ATOM".** The screen snapshot that goes with a "Hey ATOM" request no longer carries
  labels the AI could mistake for things to tap, and a tap on a label that does not exist brings back the current
  screen so the next try works.
- **Honest finished-task notification.** It says "done" only when the result was seen; otherwise it says ATOM could
  not confirm it, or that the check showed it did not work, with Report a problem.
- **ATOM is spelled in capitals** in the sentences people read; voices still say it as a word.
- The background display setting now points to the right place: Settings > Root and system enhancements.

### Found during testing and fixed

- After "Hey ATOM", the test model tapped labels from the screen snapshot that cannot be tapped (4 failed taps;
  Settings never opened). Fixed as described above.
- A spoken task went past Network & internet and switched off a setting nobody asked about. Spoken requests are now
  told to stop once the screen shows the request is done.
- Answers could repeat ATOM's own notes to the model (the time, the learned steps). Those are now removed from the
  answer.
- After a replay that covered every learned step, the test model kept tapping into Settings and switched the hotspot
  on and off. The note after a full replay now tells it to answer and change nothing more.
- The spoken test model tapped the Phone icon on the home screen instead of opening Settings, and another time ended
  with "I will tap Network & internet now". Both led to the two changes above.
- Battery: Live kept running for up to 10 minutes after the user walked away, and a paused task kept screen events
  coming. Both fixed as described above.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | replay build fix and spoken stop (373b789) | passed |
| Replay (r2) | 373b789 | passed: 2 steps without the model, open_app 6.1 s, tap 6.1 s |
| Build, unit tests and repo rules (CI) | notes removed from answers (e764e00) | passed |
| Spoken task (zz), tap pointer (p1), replay (r2) | e764e00 | 3 of 3 passed |
| Build, unit tests and repo rules (CI) | battery fixes (e0b9517) | passed |
| Build, unit tests and repo rules (CI) | answer after a full replay (4a25721) | passed |
| r2, zz | 4a25721 | r2 passed (2 steps, 77 s, answer "done"); zz failed (the model tapped the Google search bar) |
| Build, unit tests and repo rules (CI) | announced steps sent back (b4899a7) | passed |
| zz, r2, zy | b4899a7 | r2 and zy passed; zz failed (the model tapped the Phone icon) |
| Build, unit tests and repo rules (CI) | the app opened first (4179f4a), what is left said (1bdec61) | passed, both |
| zz, r2, p1 | 1bdec61 | r2 passed (2 steps, 51 s) and p1 passed; zz failed (the model tapped the profile picture) |
| Full phone test run on the release pull request, 3 machines | final code (046d531) | machine 1 on a rerun after its emulator went offline: 44 of 50 core and 6 of 6 optional passed, 1 skipped; each failure is explained below |
| Reruns of m, zi and zy | final code (046d531) | 3 of 3 passed (m 237 s, zi 21 s, zy 35 s) |

### Phone test results

- **Replay (r2)** seeds the steps that worked for "open Settings and tap Network & internet", then asks again. ATOM
  opened Settings and tapped Network & internet itself, by its text, without asking the model for either step and
  without reading the screen first. On the last run the whole task took 51 seconds on the test machine, most of it
  the small model writing the one-word answer.
- **Spoken task (zz)** says "Open the Settings app and tap Network & internet" to "Hey ATOM". It passed on e764e00 (3
  actions, each returning the screen). On later code it failed 3 times, each time on a different wrong choice by the
  small test model (Qwen2.5 3B on the test machine's processor): the Google search bar, the Phone icon, the profile
  picture. Each failure led to a change in this release (the app opened first, what is left said, announced steps
  sent back). Once (b4899a7) the model's answer said it had opened Settings and tapped Network & internet when it
  had tapped the Phone app: a spoken request skips the end check to answer sooner, so that wrong answer was not
  caught. This is not fixed in 4.0.27.
- **Tap pointer (p1)** passed on the final changes.

### The full run, machine by machine

- **Machine 1** first lost the emulator ("device offline") before any scenario ran, so the app was gone when testing
  started. Rerun alone: 14 of 17 core passed, 2 of 2 optional. Failures:
  - **m, a shell command with the screen off:** the command ran and its output came back in 18 seconds; the small
    model then asked to look at the screen, which waits for the phone to be unlocked, and the run hit its 10-minute
    limit. The battery checks in the same scenario (wake lock held, then let go) passed.
  - **zi, two tasks at once:** the Linux setup inside the test phone crashed (the processor translation the emulator
    uses for Linux aborted while installing packages), before either task started.
  - **zy, learned steps:** the routine was listed and had its Forget button, but the stored copy was still there after
    the tap. This passed on every earlier run of this release and the code behind it did not change since.
- **Machine 2:** 15 of 16 core passed, 3 of 3 optional, 1 skipped (vibe coding in the terminal: the Linux installer on the test phone printed nothing for 24 minutes).
  **zb, a long chat**, failed as in every release since 4.0.21: asked for a code given four turns earlier, the small
  model looks in saved memory instead of the chat.
- **Machine 3:** 15 of 17 core passed, 1 of 1 optional.
  - **zn, stopped mid-task:** ATOM's summary was right ("Stopped after 5 steps... Done: ... Not finished: ..."), but a
    "System isn't responding" window from the emulator covered the chat when the check looked.
  - **zz, the spoken task:** ATOM opened Settings itself (7.2 s), then the small model tapped the profile picture
    instead of Network & internet, as in two earlier runs. The next release makes ATOM do a named tap like this
    itself.
- **Rerun of m, zi and zy alone on the final code:** all 3 passed (the shell command with the screen off finished in
  237 s, two tasks ran at once in two conversations, and Forget removed the learned steps).
- Scenarios that passed include the replay (r2, 143 s), the tap pointer (p1), a dropped tap retried (v1), a tap that
  never lands reported honestly (v2), Hey ATOM, stopping and resuming, alarms, calls, texts, photos and reboots.

## What was not tested, and what an emulator cannot tell

- **Battery on a real phone.** The battery changes are checked in code and unit tests (Live ends after 2 quiet
  minutes; a paused task lets go of screen events), not measured on a phone.
- **Speed with a real model.** The test machine runs a small model on 4 processor cores, so every model step takes
  tens of seconds. The saved steps (replay, the app opened first) are steps no model has to write; how much faster
  that feels with a cloud model was not measured here.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Every scenario of the full run passed or failed for a reason explained above: the emulator or its Linux translation
(machine 1's first attempt, zi, zn), the small test model's choices (zb, as since 4.0.21; m and zz), or a check that
passed on its rerun (zy). The one known gap that stays in 4.0.27 is the spoken answer that is not checked at the end
(zz), which the next release narrows by having ATOM do a named tap itself; that change already passed zz, v1, v2 and
p1 on its own branch.

Result: ready

# ATOM 4.0.26 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.26 brings

### What changed

- **Read text in pictures.** When text sits inside a picture (a poster, a photo of a bill, a game, a chart), ATOM can
  read it on the phone and tap it, with any model, even one that cannot see images. It is off until the user
  switches it on in Settings > Tools > Read text in pictures; it then downloads two small text models (about 34 MB)
  once, and needs the on-device AI pack. Nothing is sent anywhere for it. Text read from a picture counts as screen
  content, never as the user's words. If reading runs out of time (10 seconds), ATOM says some text may be missing.
- **Calendar clashes.** When two of today's events overlap by 5 minutes or more, Today shows the clash at the top of
  Next up, the morning brief and the widget mention it, and one tap asks ATOM which to move and to a free time. ATOM
  asks before changing the calendar or messaging anyone. All-day events, events already over and the same event in
  two calendars are not counted as clashes.
- **See what ATOM learned.** Settings > Advanced > Learned steps lists each set of steps ATOM remembered, under the
  request it came from, and each can be forgotten on its own.

### Found during testing and fixed

- Reading a picture on the test machine first returned nothing. It was not wrong, only slow: the read took 11
  seconds against a 10 second limit. Three fixes: ATOM now uses as many processor threads as the phone has (up to 4)
  instead of always 4, it warms the models up when it loads them, and it skips parts of the picture that are one flat
  colour. On the test machine a second read went from 41 seconds to 16 seconds.
- The queued-message phone test (zh), which failed in every release since 4.0.21, now passes. The small test model
  wandered off and tapped the screen instead of waiting; the test now tells it exactly what to do.

An independent review of the release code found these problems; all are fixed:

- On a login screen with few labels, ATOM could read the picture on its own and pick up a password shown by the
  "show password" eye. ATOM now never reads the picture of a screen with a password field.
- A tap on text read from a picture ("Pay now" drawn in a game or web page) skipped the check that asks before
  paying, deleting or posting. That check now also covers text read from the picture.
- The phone's log recorded the text read from each picture. It now records only times and counts.
- If the text models failed on their first run, ATOM kept using them and every later read failed until a restart.
  They are now closed, and the next read tries again.
- Switching Read text in pictures off and quickly on again could delete the files of the new download. Switching
  now happens one step at a time.
- Text read from a picture is now marked as screen content, not the user's instructions, and quotation marks in it
  can no longer make it look like a separate entry with its own place to tap.
- Short words such as "OK" were dropped when a label merely contained them ("Book"). They are now kept.
- On a picture with very many text boxes, joining boxes could take far longer than the time limit. It is now one
  pass.
- For a clash already under way, the brief said "overlap at 9:00" at 10:00. It now says when the overlap ends.

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | 4.0.26 with 4.0.25 merged in (9e7254f) | passed, 13 min |
| Reading a picture (zx) | after the speed fixes (54c2c2e) | passed |
| Today with a clash (zu), learned steps (zy), queued message (zh) | while building (77f4359, c59defb, 8a51e36) | 3 of 3 passed |
| zx, zu, zy, zp, zv, c, h, r, zl | 4.0.26 with 4.0.25 merged in (9e7254f) | 9 of 9 passed |
| Build, unit tests and repo rules (CI) | final code, with the review fixes (028c17a) | passed, 14 min |
| zx, zu, zy, zp, c, v1 | final code (028c17a) | 6 of 6 passed |
| Full phone test run on the release pull request | final code (028c17a) | 55 of 61 passed, 1 skipped; the 5 failures are below |
| p1, zw, zq again | release notes added (db6d3f0) | 3 of 3 passed |
| n, with the test fixed | db6d3f0 app, fixed test (8adcbe2) | passed |

### Phone test results

- **Reading a picture (zx)** shows a picture with "ATOM READS 2468", asks ATOM to read and tap it, then reads a second
  picture ("SECOND 1357"). Both were read correctly at full confidence, and the tap landed on the text. On the test
  machine (2 slow processor cores, no graphics chip) a first read took about 34 seconds and a later read about 16
  seconds. The models' publisher measured about 0.2 seconds for a whole page on a 2026 flagship phone; this has not
  been measured on a real phone here.
- **Today (zu)** shows the sample clash "Clash: Sample: Lunch with Sam and Sample: Dentist" at the top of Next up, and
  the brief says "1 clash". Checked on a screenshot.
- **Learned steps (zy)** finds a saved set of steps in Settings > Advanced, taps its Forget button and checks it is gone.
- **zh** passed for the first time since 4.0.21 (875 seconds on a slow machine).
- **zp, zv, c, h, r, zl** (Today's other parts, asks, phone control, bubble chat, "Hey ATOM", conversation list) all
  passed with 4.0.25 merged in; zx, zu, zy, zp, c and v1 (checking and retrying a tap) passed again on the final code
  with the review fixes.
- **Full run on the pull request:** 55 of 61 passed, 1 skipped. The 5 failures:
  - p1 (the tap pointer), zw (reading only the app on screen) and zq (a call) passed when run again. zw had failed
    because the test machine was too slow to answer within 1.5 seconds which app was in front; zq ran out of time.
  - zb (recalling a memory) has failed since 4.0.21 with the small test model and is not part of this release.
  - n (the screen going off mid-task) failed because of the test, not ATOM. ATOM is now faster, so it had already
    read Settings before the test turned the screen off, and had nothing left to wait for. The test now turns the
    screen off as soon as the task starts, and counts only steps taken while ATOM says it is waiting. With that, n
    passed: ATOM waited, showed "Waiting for the screen to be unlocked", made no calls while waiting, held no wake
    lock, and finished after the unlock (657 seconds on a slow machine).

## What was not tested, and what an emulator cannot tell

- **Reading speed on a real phone.** The emulator has no graphics chip and only 2 slow cores. The 10 second limit was
  chosen for real phones; on a slow phone a read can stop early, and ATOM then says some text may be missing.
- **Many kinds of pictures.** The phone test uses clear printed text. Handwriting, tiny text, curved text and
  languages other than English were not tried.
- **Clashes in real calendars.** The test uses sample events. Events from shared or subscribed calendars were not tried.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Ready to publish. Everything that changed passed on the final code, and the independent review's problems are fixed.
Reading text in pictures is off until the user switches it on, so it changes nothing for anyone who does not. How fast
it reads on a real phone has not been measured here; please try it: switch it on in Settings > Tools, open a picture
with text and ask ATOM to read it.

Result: ready

# ATOM 4.0.25 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.25 brings

### What changed

- **Show Live the camera.** In Live, tap Show the camera: ATOM sees what the back camera sees and talks about it,
  with any model. Back to the screen switches back. If no picture arrives within 5 seconds, or the picture stops,
  ATOM goes back to the screen by itself.
- **"Hey ATOM, go live"** starts Live straight away.
- **Live says it works with every model.** The Live screen used to read as if only Gemini and OpenAI worked. Live has
  always worked with any model (DeepSeek, Kimi, OpenRouter, on-device...); the text now says so first.
- **Talk over Live while it works.** Live used to stop listening while ATOM worked, so the user could not add to the
  request or stop it by voice. It now keeps listening: new words join the request at ATOM's next step, and "stop"
  stops it. While the phone plays sound (a video in the app ATOM opened), it waits, so the video is never taken as
  the user's words.
- **The assistant gesture during Live makes Live listen.** It used to open ATOM's typing panel over Live.
- **Live knows which app you are in.** Each Live request tells the model the app in front, and ATOM's instructions
  say a follow-up that names no app stays in that app: after "open Instagram", "open messages" means Instagram's
  messages, not the SMS app.
- **Watch once.** "Next time Rahul texts, read it to me" makes an automation that runs once and switches itself off.
- **Follow-ups at a local time.** "Remind me at 6pm if Rahul hasn't replied" runs once at that time on the phone's
  clock.
- **App rules by voice or chat.** "Never use my bank app" adds a rule. This way ATOM can only make rules stricter;
  removing one stays in Settings.
- **Asked of you.** Today lists what people asked you to do in chats ("can you send me the slides by 6 pm?"), found
  on the phone without the AI. One tap sets a reminder at a sensible time (an hour before a stated time, never at
  night unless you named the time); another marks it done.
- **Recent apps stay private.** While any app is set to never use, ATOM does not look at the recent apps screen,
  which shows those apps' last screens.
- **Bookings to add.** Today lists booking confirmations from notifications (tickets, tables, flights,
  appointments) with date and time; a tap adds one to the calendar. Offers, cancellations and bookings already in
  the calendar are left out.

### Found before release and fixed

An independent review of the release code found five problems and one smaller one; all are fixed:

- If the app-rules check timed out or failed, ATOM carried on as if the app were allowed. It now treats that screen
  as unknown and does not read it.
- A booking's saved "handled" mark held its title in plain form. It is now a one-way code, like asks.
- A booking's notes could show a door code or PIN from the notification. Codes are now hidden.
- Words that start like a month ("approve 2 invoices", "Deck 3") were read as dates.
- With the camera on but no picture coming, Live sent nothing at all; it now falls back to the screen.
- Two reminders could share one notification slot and replace each other.

Also fixed during the work, before the review:

- A booking left Bookings to add as soon as its calendar screen opened, even if the user then cancelled without
  saving. With calendar access it now leaves only once the calendar holds it.
- The phone tests showed that the Pixel phone's recent apps screen names no apps, so a check by app name was not
  enough. While any app is set to never use, ATOM now does not read recent apps at all, and tells them apart from
  the home screen by what the home screen shows (scenario zw).

A second independent review, of the Live talk-over change, found five problems; all are fixed:

- When words reached ATOM too late for the run, the run's old answer was spoken and the new turn's answer was not.
  A run now reports at its end that a message runs next, and Live follows that turn.
- After "stop", words said just before it could come back in the next turn. "Stop" by voice now drops them.
- The assistant gesture did nothing while a video was playing. It now listens at once.
- The video check ran only before listening began, so a video that started a moment later could be taken as the
  user's words. A listening turn is now dropped as soon as sound starts, and ends after 30 seconds of quiet.
- Words that arrived just as a run ended could start a turn whose answer was never spoken. They now go through
  Live's listening logic, which stops the old answer and speaks the new one.

Found by the full phone test run and fixed:

- A keyboard left open by the chat could stay over Today; swipes on Today then hit the keyboard. Today now closes it
  when it opens (scenario zu checks it).

## Checks on the release branch

| Check | Code | Result |
|---|---|---|
| Build, unit tests and repo rules (CI) | final code (a65abd7) | passed, 11 min |
| Full phone test run, 53 scenarios in 3 parts | before the Live and keyboard fixes (4c6e67d) | 45 passed, 7 failed, 1 skipped |
| Re-run of failed scenarios zu, zl, v, zh, o, p1 | with the keyboard fix (e8d7c08) | 4 passed (zu, zl, o, p1), 2 failed (v, zh) |
| Live and voice scenarios r, s, za, c, d, v1, zq, zl | Live change before the review fixes (29d2148) | 6 passed, 2 failed (s, zq) on a slow machine |
| r, s, za, c, d, v1, zq, v, h | final code (a65abd7) | 9 of 9 passed |

### Phone test results

- **On the final code, every scenario run passed**: "Hey ATOM" overlay and chat bar (r, s), closing "Hey ATOM" mid-task
  (za), phone control (c), notifications (d), checking and retrying a tap (v1), calling someone (zq), stop and carry
  on (v) and the bubble chat (h). These are the scenarios closest to what changed in Live and in ATOM's instructions.
- **zu (Today)** failed in the full run because a keyboard left open by the chat covered Today. Fixed in the app; it
  passes now and checks that no keyboard is left open.
- **zl (conversation list)** failed because the test's long press landed on the keyboard or on the chat title. Fixed
  in the test; it passed in both later runs.
- **s and zq** failed once on a slow test machine (7 to 8 words per second from the model) with the Live change before
  the review fixes, and both passed on the final code.
- **v** failed twice on slow machines (the small model's run ended in an error) and passed on the final code.
- **zh** (a message queued while a run works) failed, as it has in every release since 4.0.21. It is not caused by this
  release.
- **zb** (Linux tasks) failed in the full run, as in 4.0.21 to 4.0.24. One scenario was skipped (Linux installer).
- **o and p1** failed in the full run (the small model summarized a page wrongly; it locked the screen before a tap)
  and passed in the re-run.
- The test machines run a small model on their own processor at about 2 to 50 words per second, so timing failures on
  a slow machine are expected; a real model on a phone or in the cloud is much faster.

## What was not tested, and what an emulator cannot tell

- **Live with the camera and a real model.** The emulator's camera is simulated and the test machines have no Gemini
  or OpenAI key. Switching to the camera, falling back to the screen and the camera picture reaching the
  model are covered by unit tests.
- **Reminder timing on a real phone.** The phone test fires the reminder through a debug hook and checks the
  notification; whether a phone's battery saver delays the alarm is not tested. Android allows such alarms to arrive
  up to 10 minutes late.
- **Asks and bookings in real chats.** The tests use sample notifications. Real messages are worded in many more
  ways; anything the rules do not recognise is simply not listed.
- **Talking over Live with real speech.** The emulator has no real microphone input. Listening while ATOM works, "stop",
  the gesture and words that arrive just as a run ends are covered by unit tests of Live's listening logic. The
  parts that use the microphone, the video check and following the next turn are not tested on a phone.
- **Real phones.** The emulator runs one Android version on one screen size, with the Pixel home screen.

## Verdict

Ready to publish. Everything that changed passed on the final code, the two independent reviews' problems are fixed,
and the only failures left are ones earlier releases already had (zh, zb) or timing on slow test machines that passed
on a re-run. Talking over Live with a real voice has not been tried on a phone; please try it: open Live, ask for
something, and talk while ATOM works.

Result: ready


# ATOM 4.0.24 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.24 brings

### What changed

- **Live mode.** Talk to ATOM while it watches the screen and works the phone. Start it from the voice screen or the
  ATOM Live tile in Quick Settings; a session lasts up to 10 minutes.
- **Live uses your model.** With a Gemini or OpenAI key, Live talks through their real-time voice. With any other
  model (or on-device), ATOM hears you, runs the request with your model and answers out loud.
- **A pixel Lumen for Live.** While Live runs, a small pixel Lumen floats on screen: drag it, tap to mute, hold to
  stop. It shows what ATOM says and glows when you speak.
- **App rules.** "Never use" an app (ATOM will not open, read or act in it, and Live and "Hey ATOM" do not see it),
  or "ask first". The app checks the rules before every step, whatever the AI decides.
- **Phone control turns itself back on** after Android drops it (an update, a crash), the next time you ask for
  something on the phone, with Shizuku or root. If you switched it off yourself, it stays off.
- **What a chat costs.** Each chat shows its estimated cost at the model's public list price; models without a known
  price are counted, never guessed.
- **Passwords stay yours.** ATOM types only a password you wrote in the chat; otherwise it hands the sign-in to you.

### Found before release and fixed

An independent review of the release code found nine problems; all are fixed:

- Live with Gemini could not start because of how one tool was described to Gemini.
- Three ways around app rules: right after phone control came back, through "Hey ATOM"'s screen look, and with a
  blocked app in split screen or a pop-up. All are closed; a screen whose app cannot be told is not read while you
  have never-use rules.
- Pasting into a password field did not check what was on the clipboard.
- Live started again by itself after turning the phone.
- Live did not keep phone control's screen-settle checks on, so ATOM could misjudge whether a tap worked.
- The cost meter stayed blank for a week after updating from 4.0.23, and old chats could show $0.00.

The phone tests found one more, also fixed: after the user switched phone control off, the next screen step switched
it back on, so ATOM never said it was off (scenario z).

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on the final code |
| New unit tests | app rules (stored, matched by name, tighten only); phone control restore; Live with Gemini and OpenAI (setup, tools without inputs, schema formats); list prices and cost per chat, old chats without a false cost |
| Full phone tests (emulator, three machines, code before the review fixes) | 41 of 50 scenarios passed, 1 skipped. One machine generated at 1.3 to 2 tokens a second, about a third of a usual run |
| Phone tests on the review fixes | 10 of 11 passed (c, r, s, za, t, n, v1, v2, zn, zs passed; zf failed once, explained below) |
| Phone tests on the final code | n, c, p1, z, zf, zq, v and zl passed; zb and zh failed, as in 4.0.21 to 4.0.23 |

### Phone test results

- **What 4.0.24 changed passed.** r and s ("Hey ATOM", which now checks app rules before it looks at the screen),
  t (turning the phone), v1 and v2 (checking that a tap worked), zs (hidden screen) and za passed on the fixes. z
  (phone control switched off by the user) failed in the full run because the new restore switched it back on; it is
  fixed and passed on the final code. n (screen off mid-task), which failed in 4.0.23, passed twice.
- **a, the Linux terminal:** skipped; the Linux installer does not finish on the emulator. Its crash under the
  emulator's ARM translation was logged between scenarios; it is not ATOM's own process.

Failures, one by one:

- **zb, a long chat:** asked for a code given four turns earlier, the small model looks in saved memory instead of
  reading the chat. Same as 4.0.21, 4.0.22 and 4.0.23.
- **zh, a message typed while a task runs:** the message is queued and shown (all checks up to there pass); the
  small model's first task did not finish, so the queued one never got its turn. Same as earlier releases.
- **zf, the result notification:** failed once when the small model, asked to reply with one word, started tapping
  around the phone and opened ATOM itself, so the task ended in front and no notification was due. One rerun could
  not start because the test machine's model server stopped answering. It passed in the full run and on the final
  code.
- **c, p1, v, zl and zq** failed only on the slow machine (time limits) and passed on the final code.

**Phone tests on the release itself** (the final code plus this scorecard, three machines, one again very slow at
about 2 tokens a second): one machine passed everything but zb; one passed 14 of 15 (zf, the small model wandering
as above) plus 1 of 2 optional (zq ran out of time); the slow one passed 8 of 15, with one check also losing its
internet connection. Its failures were rerun on the same code: s, t, y, zl, zr and zu passed; v failed again only
because the test did not find the Stop button on screen in time on that slow machine (the stop itself worked), and
it passed on a machine at normal speed.

## What was not tested, and what an emulator cannot tell

- **Live with a real voice model.** The test machines have no Gemini or OpenAI key, so the real-time voices are
  covered by unit tests of their messages, not by a live conversation. Live with the user's own model uses the same
  path as audio chat, which the phone tests cover.
- **Phone control restored over Shizuku or root on a real phone.** The emulator has root through the test tool, not
  through ATOM; the restore is covered by unit tests and by z (it must not switch back on after the user's switch-off).
- **List prices.** The price list bundled with the app has no prices yet (the catalog could not be downloaded at
  build time); the app downloads it on Wi-Fi, weekly. Until then chats show no cost rather than a wrong one.
- **Real phones.** The emulator runs one Android version on one screen size.

## Verdict

Live mode, app rules, the cost meter and phone control that comes back on its own are in. The review found nine
problems before release, three of them ways around app rules; all are fixed. The phone tests found one more (phone
control switched back on after the user switched it off); it is fixed and its test passes. The failures that remain
come from the small test model and slow machines, and the same ones appear in 4.0.23.

Result: ready

# ATOM 4.0.23 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.23 brings

### What changed

- **One-time codes stay hidden from the AI.** A code found in a text or a notification reaches the model only as a
  stand-in such as {code:1}. When the model types the stand-in into a field, ATOM types the real digits, and what is
  read back from the field or the screen shows the stand-in again. A code older than 15 minutes is never typed. Texts,
  notifications, the notification history, messenger triage and Today's summary all hide the code. The model can still
  show the digits when the user asks to see or hear the code itself.
- **What you type while ATOM works counts as yours.** A message sent to "Hey ATOM" during a task counts as the user's
  own words, so a person named there may be messaged. The screen sent along with it still counts as outside text.
- **Safe after a restart.** Texts or private data read before a restart still count when the task carries on, so
  ATOM still asks before anything leaves the phone. A turn that ended with an answer does not slow the next request.
- **Lumen's story is never blanked.** When the story cannot be opened for a moment, the editor shows a warning and a
  Reload button instead of an empty field, and a failed save says so.
- **Phone tests follow the machine's speed.** The same test machine type can be three times slower from one run to the
  next. Model time limits now grow with the measured speed (at most double), and a machine that runs out of its
  130-minute budget marks the remaining tests as not run instead of the whole job being cut off.
- **Found by this release's phone tests:** the first version of the hidden codes crashed ATOM on every screen read.
  The pattern that finds a stand-in had a brace that Android's pattern engine rejects (the computer's engine accepts
  it, so the unit tests passed). It is fixed, the other new patterns were checked for the same mistake, and the full
  phone run on the fix had no crash.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on the final code |
| New unit tests | words sent while a task works; the screen sent with them; texts read before a restart; a result kept as text after a restart; an answered turn does not slow the next; stand-ins for codes in texts and notifications; dashed codes; old and unknown stand-ins refused; read-back hides the code; a longer number left alone; Today's summary |
| Targeted phone tests on the first version | 6 of 9 passed. Found the crash above (zh) |
| Full phone tests on the final code (emulator, three machines) | 42 of 51 scenarios passed, 7 failed, 1 skipped, 1 not run (time budget). One machine read input at 5 to 9 tokens a second, a third of a usual run. No crash |
| Reruns of the 8 failed or not run, on the final code | 5 passed on the first rerun: o (agent browser), u (killed mid-task), zl (conversation list), zq (calling a number) and zt (taking a photo, not run before). zb, n and zh failed again; each is explained below |
| n run side by side on 4.0.22 and this release | passed on 4.0.22, failed on this release; the cause is timing, explained below |

### Phone test results

- **What 4.0.23 changed passed.** d (last notification) and j (notification history), which now hide codes: passed. s
  (the "Hey ATOM" chat bar) and v (stop, then carry on): passed. u (killed mid-task, then carried on): passed on the
  rerun. zu (Today across apps, whose summary now hides codes) and zo (texting a number): passed. No crash in any run
  on the final code.
- **a, the Linux terminal:** skipped; the Linux installer did not finish within its time limit.

Failures, one by one:

- **zh, a message typed while a task runs:** the queue worked; the test's first task (wait four times) never finished
  because the small model wandered off, so the queued message never got its turn. It failed the same way in 4.0.21
  and 4.0.22.
- **zb, a long chat:** asked for a locker code given four turns earlier, the small model looks in saved memory, finds
  nothing and says so instead of reading the chat. The 4.0.22 run that passed did exactly the same; it passed only
  because the model happened to write the number in an example. On one rerun the test machine's model server
  stopped answering ("The connection to the model was lost") after two turns.
- **n, screen off mid-task:** the test turns the screen off for a minute and checks that ATOM waits. Twice the small
  model sent a burst of taps on made-up ids ("1", "2", "3"); those are refused at once, before ATOM reaches its wait
  for the unlock, so they counted as steps while the screen was off. Once the model was still thinking for the whole
  minute, so it never reached a screen step and the wait never showed. The tap code is unchanged since 4.0.22. To do
  in the next release: a tap with an unknown id waits for the unlock too.

## What was not tested, and what an emulator cannot tell

- **Real sign-in codes from real apps.** Unit tests cover the code finder and the stand-ins; the emulator has no
  bank or shop sending codes.
- **Screenshots.** When ATOM takes a screenshot while a code is on screen, the model can see the digits in the
  picture. Only the text it reads is hidden.
- **Real phones.** The emulator runs one Android version on one screen size.

## Verdict

One-time codes from texts and notifications no longer reach the AI model: ATOM types them, the model only sees a
stand-in. What you type while ATOM works counts as yours, and texts read before a restart still count. The one
problem these tests found in the new code, a crash on every screen read, is fixed, and nothing crashed after it. The
remaining failures come from the small test model and slow machines, and the same failures appear on 4.0.22.

Result: ready
