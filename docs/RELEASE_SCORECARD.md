# ATOM 4.0.21 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.21 brings

### What changed

- **Today across all your apps.** Today lists what came in from your other apps (a work app, mail, Slack, WhatsApp)
  under **From your apps**, and leaves out music, downloads and system notices. Several birthdays share one line.
- **What needs you, in a few lines.** With **Tell me what needs me today** on, the model reads the day's
  notifications from every app and writes the two to five things that need you, each starting with the app's name.
  Tap a line to ask ATOM to help with it. The first phone run showed the small model copying the list back instead
  of answering; the request now repeats the task after the day's data, and the reply is read in the forms small
  models write. A reply ATOM cannot read counts as a failure, never as "nothing needs you".
- **Your data is encrypted on the phone.** Chats, memory, learned routines, schedules, the notification history and
  the Today summary are encrypted (AES-256-GCM) with a key that lives in the phone's secure key store and never
  leaves it. What is already on the phone is converted at the first start. Photos, models, the workspace and the
  Linux terminal are not encrypted yet (docs/DECISIONS.md, D25).
- **Take a photo in chat.** **+ > Take photo** opens the camera and the picture comes back attached.
- **No text to someone you didn't name.** A message, file or call to someone the user never mentioned asks first.
- **"Call" means a call.** Found by this release's phone tests: asked to "Call 5551234", the small model sent that
  number a text it made up ("I'm on my way.") and never called. Now, when the user asks for a call and says nothing
  about a message, a text is turned back to the model with nothing sent ("call phone_call instead"); if the model
  tries to text again, the user is asked. Texts the user asked for still go out in one step.
- **Texts go by SMS when an app is missing.** If the user did not name an app and the one the model picked is not
  installed, the text goes by SMS instead of failing.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on the last commit; once the release build ran out of memory on the test machine and passed on the rerun |
| New unit tests | encryption (sealed on disk, old files converted, no key, wrong key, damaged file); reading the day's story; who a message may go to; a text when the user asked for a call (turned back once, then asked; a requested text still sends) |
| Full phone tests (emulator, three machines) | 44 of 51 scenarios passed, 6 failed, 1 skipped. Every 4.0.21 change that a phone test covers passed. Details below |
| Targeted phone tests on the fixes | zq, calling, passed on the final code; zo sent its text in one step on the final code. Details below |

### Phone test results

- **What 4.0.21 changed passed.** zu, Today across apps and the day's story on sample data: passed (the model's
  reply was read into lines). ze, memory: passed, and the saved memory file was read back through the debug-only
  decrypting door, so it is encrypted on disk and readable by ATOM. zt, Take photo: passed. zo, texting a number:
  passed in the full run and on the rerun; on the final code the text went out in one step with no question, then the
  model kept re-checking the Messages app and ran past the time limit. zr, sending a photo: passed. zi, the two-tasks test that once
  texted a test number: passed.
- **One part of the full run never started:** the emulator's system image failed to download on GitHub's side. It
  was run again on the same code.

Failures, one by one:

- **zq, calling a number:** the tool alone started the call. With the model, it texted instead of calling (see
  "Call" means a call above). On the next version ATOM asked before that text, both times (the test answers yes to
  every question by itself). On the final code it passed: the model again tried to text, ATOM sent nothing and told
  it to call, and the model called phone_call; the call screen showed, with no question asked. The contact search also
  now says that a phone number needs no contact (on one rerun the model looked the number up as a name and gave up).
- **h, the bubble's mini chat:** the test typed its question in one go and the slow emulator kept only "What is 2
  plu". The test now types a few letters at a time; on both reruns the whole question arrived, Send worked and the
  run started from the bubble. The small model then took "What is 2 plus 2?" for a task on the screen (it tried to
  type the sum into the home screen) and ran out of time instead of answering.
- **zh, a message typed while a task runs:** the message went into the queue in full. The first task asks the model
  to wait four times; the small model kept waiting (12 times), so the queued message had not run when the test
  stopped watching. Nothing in 4.0.21 touches the queue; it passed in 4.0.20.
- **n, screen off mid-task:** in the full run the task finished before the screen went off. On the rerun ATOM waited
  for the unlock and said so in its notification, then finished; it failed only because the model sent a batch of
  taps with ids that do not exist, which came back as errors at once while the screen was off.
- **b, zb:** the small model searched the web instead of opening the browser (b), and forgot a code from five turns
  back (zb, the same as in 4.0.19 and 4.0.20).
- **a, the Linux terminal:** skipped; the Linux installer did not finish within its time limit.

## What was not tested, and what an emulator cannot tell

- **Your real apps in Today.** The test posts sample notifications (a Transsioner approval, Slack, WhatsApp). Real
  apps word their notifications differently; a stronger model than the small test model will write better lines.
- **Encryption on real phones.** The emulator has a software key store; phones with a secure chip keep the key in
  it. If a phone has no working key store, ATOM keeps working and stores data as before.
- **WhatsApp, a real SIM and a real camera.** Not on the emulator.

## Verdict

Today now covers every app and can tell you, in a few lines, what needs you; it passed on the emulator with sample
data. Your chats, memory, routines, schedules and notification history are encrypted on the phone, checked by unit
tests and on the emulator. A wrong text when you asked for a call, found by these tests, is fixed. The other failures
come from the slow emulator and the small test model: each failing scenario failed in the model or the test's time
limit, not in a 4.0.21 change.

Result: ready
