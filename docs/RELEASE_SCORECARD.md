# ATOM 4.0.17 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.17 brings

The owner asked for a text like "tell Sam I'm running late" to go out without pressing Send a second time, and for
the open list to be closed quickly.

### What changed

- **One-step texts (send_message).** ATOM finds the contact (or takes a number), opens SMS, WhatsApp or Telegram on
  the chat with the text typed, taps Send itself and reads the chat again to see the message leave the box. It
  asks only when a name fits more than one number. The instructions no longer tell ATOM to ask "shall I send it?".
  If the check cannot see the message go out and ATOM then taps Send by hand and it works, the task counts as done.
- **A hard stop before paying, deleting or posting.** A tap on a button such as Pay, Buy now, Place order, Delete,
  Move to trash, Post or Publish waits for the user's yes, whatever the "Ask before taps and typing" setting says.
  Send is not on that list, so requested messages are not held up.
- **Camera (take_photo).** "What plant is this?" opens the phone's camera app; the user takes the photo, ATOM looks
  at it once and the file is deleted. ATOM needs no camera permission. With a model that cannot see images, ATOM
  says so instead of opening the camera.
- **Today.** A screen (side drawer, a card on the empty chat, the route `today`) with the next calendar events, chats
  waiting, missed calls and ATOM's coming tasks, an "ATOM Today" home-screen widget that redraws only when
  something changes, and a morning summary notification that is off by default. No new permissions; each part shows
  only what ATOM is already allowed to read.
- **Pop-ups.** When a screen read finds a pop-up such as "Rate this app" or "Update available" with a "Not now"
  button, ATOM is told and closes it before carrying on. Permission prompts are flagged too.
- **Learned steps.** After a phone task that was checked and worked, ATOM keeps the apps and steps (never typed text)
  and offers them as a guide the next time a similar request names the same app. At most 40 are kept.
- **Ask ATOM in the text menu.** Selecting text in any app offers "Ask ATOM", which starts a chat with that text.
- **Tests run faster.** The phone tests now run as two halves side by side, so the whole set fits in the time limit.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on the release branch; again on the release pull request before the merge |
| New unit tests | send rule in both instructions; pay, delete and post buttons; tap guard; pop-up notes; learned steps; contact matching, links and the Send button; a hand tap on Send finishing a text; camera routing; Today (about 25) |
| Phone tests (emulator, two halves) | on the release pull request run |
| Screenshots, dark and light, including Today and the widget | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **WhatsApp and Telegram.** They are not on the emulator. SMS is tested where the emulator has a messages app.
- **The camera.** The emulator has no real camera; the tool, its routing and the refusal for models without vision
  are covered by unit tests and builds only.
- **The morning summary at its set time and the widget on a real launcher.** The tests post the summary on demand
  and draw the widget's real views on a test screen.

## Verdict

Each change is covered by unit tests and the builds. The merge waits for the release run.

Result: ready
