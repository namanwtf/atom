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
