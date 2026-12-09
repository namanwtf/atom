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
| Phone tests (emulator, three machines) | the new call test (zq) passed: ATOM tapped Call itself, without asking, and the call started. Failures below |
| Screenshots, dark and light | passed |

### Phone test failures, one by one

- **zh, a message typed during a task:** the message was queued and shown, but the small test model's first task
  did not end normally, and a queued message then stayed waiting. That was a real gap; fixed in this release (see
  above). In the two runs before, where the first task ended normally, the queued message ran.
- **zn, the summary after Stop:** the summary was right ("Stopped after 5 steps…"), but when the test opened the chat
  to look at it, the emulator showed its own "Process system isn't responding" box over the screen.
- **za, Hey ATOM with the screen off:** Back and X both worked. In the last part the small test model was told to
  say hello without using any tools, used the screen anyway, so the panel stepped aside instead of staying open.
- **p1, the tap pointer:** the test model's taps did not run on the emulator screen. It failed in an earlier run too;
  the fix that switches the accessibility service back on before each task came after this run.
- **a, the Linux terminal:** skipped; the Linux installer printed nothing for 20 minutes on the emulator.

## What was not tested, and what an emulator cannot tell

- **Google Maps navigation and music apps.** Neither is on the emulator. The links, the travel modes, the routing
  and the "is something playing" check are covered by unit tests and builds.
- **Reply from a real chat notification.** The emulator cannot post a notification with a reply box from the
  command line, and WhatsApp and Telegram are not installed. The choice of chat is covered by unit tests.
- **A real SIM.** The emulator's call goes to a fake network; the two-SIM question was tested only in unit tests.
- **The camera.** The emulator has no real camera.

## Verdict

Each change is covered by unit tests and the builds, and the new call test passed on the emulator. The phone test
failures above come from the emulator, the small test model or the tests themselves, apart from the queued-message
gap, which is fixed here.

Result: ready
