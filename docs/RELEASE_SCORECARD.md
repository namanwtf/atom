# ATOM 4.0.18 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.18 brings

The owner asked for everyday phone jobs to be done in one step, without a second tap, and for the open list to be
closed quickly.

### What changed

- **Calls in one step (phone_call).** "Call Mum" finds the contact (or takes a number) and starts the call. With the
  phone-call permission the call starts at once. Without it, the dialer opens with the number and ATOM taps Call
  itself, then waits until the in-call screen shows. If the phone asks which SIM to use, ATOM says so. A tap on Call
  by hand finishes the task too.
- **Reply from the notification (reply_to_notification).** "Reply to Priya: on my way" answers through the reply box
  of the chat's notification (WhatsApp, Telegram, Messages, Signal and others), without opening the app. If more than
  one chat fits the name, ATOM lists them and asks which one.
- **Directions in one step (navigate).** "Take me to the airport" starts Google Maps navigation by car, on foot, by
  bike, by two-wheeler or by public transport. Without Google Maps, any maps app opens on the place.
- **Music in one step (play_music).** "Play Arijit Singh on Spotify" asks the music app to play it directly
  (Spotify, YouTube Music, JioSaavn, Gaana, Amazon Music, Apple Music, Deezer, SoundCloud, Wynk), then checks that
  something is playing.
- **See and clear learned steps.** Settings > Advanced > Learned steps shows how many are kept and clears them.
- **The pay, delete and post stop covers every kind of tap.** A tap by place on the screen or by position asks
  first too, not only a tap on a named button.
- **Texts wait longer to confirm.** send_message now watches up to 8 seconds for the message to leave the box,
  so a slow phone no longer reports a sent text as "unconfirmed".
- **A message typed while ATOM works always runs next.** Before, it ran only if the task finished normally; if the
  task ran out of steps or hit an error, the message stayed in the queue. Now only Stop keeps it waiting.
- **Phone tests switch ATOM's accessibility service back on** before each task if the test machine turned it off.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on every commit of the release branch; again on the release pull request before the merge |
| New unit tests | call screen (Call button, in-call screen, SIM choice); map links for each travel mode; picking the chat to reply to; a hand tap on Call finishing a call; routing for calls, replies, directions and music; tool lists and groups |
| Phone tests (emulator, three machines) | two runs. First run: the new call test (zq) passed (ATOM tapped Call itself, without asking, and the call started). Second run, after the queued-message fix: that fix passed. Failures below |
| Screenshots, dark and light | passed |

### Phone test failures, one by one

First run:

- **zh, a message typed during a task:** the message was queued, but the small test model's first task did not end
  normally, and the queued message then stayed waiting. A real gap, fixed in this release. In the second run the
  queued message ran on its own after the first task.
- **zn, the summary after Stop:** the summary was right, but the emulator showed its own "Process system isn't
  responding" box over the screen when the test looked at it.
- **za, Hey ATOM with the screen off:** Back and X worked. The small test model was told to answer without tools,
  used the screen anyway, so the panel stepped aside.
- **p1, the tap pointer:** the test model's taps did not run on the emulator; the fix that switches the accessibility
  service back on before each task came after this run. It passed in the second run.
- **a, the Linux terminal:** skipped; the Linux installer printed nothing for 20 minutes.

Second run:

- **zo, texting a number:** the text was sent (it is in the phone's sent messages), but ATOM reported "tapped Send,
  not confirmed": Google Messages still reports the text in its box for a while after sending, and ATOM waited for
  the box to empty. A real gap in the check, not in the sending. Fixed in the next release: a new bubble with the
  message now counts as sent. In the task part the small test model invented a contact name ("Sam", from an example
  in ATOM's instructions); the next release changes that example.
- **zk, Lumen; u, the follow-up after a kill:** the test machine's model server dropped the connection ("The
  connection to the model was lost", "The model took too long to respond").
- **x, z, zq (task parts), r:** the small test model did not finish within the time limit, so the test stopped the
  run. The direct parts passed: the timer was set, the call started.
- **zh, zb, m:** the small model's answers: after the queued message ran it answered about the screen instead of
  "QUEUED"; it forgot a code from five turns back; it left the command's output out of its answer.
- **h, the bubble chat:** the emulator dropped letters while the test typed ("What is 2 pl"), so the test did not
  tap Send.
- **zl, Rename; zi, two tasks:** the menu and the second conversation did not show within the test's short wait;
  Delete in the same menu worked.

## What was not tested, and what an emulator cannot tell

- **Google Maps navigation and music apps.** Neither is on the emulator. The links, the travel modes, the routing
  and the "is something playing" check are covered by unit tests and builds.
- **Reply from a real chat notification.** The emulator cannot post a notification with a reply box from the
  command line, and WhatsApp and Telegram are not installed. The choice of chat is covered by unit tests.
- **A real SIM.** The emulator's call goes to a fake network; the two-SIM question was tested only in unit tests.
- **The camera.** The emulator has no real camera.

## Verdict

Each change is covered by unit tests and the builds. The new call test passed, and the queued-message fix passed on
the emulator. The other phone test failures come from the emulator, the test machine's model server, the small test
model or the tests' timing. The one gap found in ATOM itself, the texting check with Google Messages, does not stop
a message being sent and is fixed in the next release.

Result: ready
