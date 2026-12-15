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
| Reruns of the 8 failed or not run | RERUN |

### Phone test results

RESULTS

## What was not tested, and what an emulator cannot tell

- **Real sign-in codes from real apps.** Unit tests cover the code finder and the stand-ins; the emulator has no
  bank or shop sending codes.
- **Screenshots.** When ATOM takes a screenshot while a code is on screen, the model can see the digits in the
  picture. Only the text it reads is hidden.
- **Real phones.** The emulator runs one Android version on one screen size.

## Verdict

VERDICT

Result: pending
