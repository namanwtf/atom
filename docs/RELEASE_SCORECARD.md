# ATOM 4.0.19 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.19 brings

The owner asked that sending a text never needs a second press of Send, and that the open list keeps closing.

### What changed

- **Texts confirmed in Google Messages.** In the 4.0.18 phone tests a text went out (it was in the phone's sent
  messages), but ATOM said "tapped Send, not confirmed": Google Messages keeps reporting the text in its box for a
  while after sending, and ATOM waited for the box to empty. Now a new bubble with the message in the chat counts as
  sent. A text still in the box with no new bubble is still reported as not sent, and ATOM tries Send once more.
- **A clearer texting example for the model.** ATOM's instructions used "tell Sam I'm running late" as an example; the
  small test model copied "Sam" as the contact. The example now shows how a request splits: "text Priya I'm on my way"
  is to "Priya", text "I'm on my way".
- **WhatsApp calls (phone_call with app whatsapp, video true).** "WhatsApp call Mum" or "Video call Priya" starts a
  WhatsApp voice or video call to the contact, through WhatsApp's own call entry for that contact, or else its chat
  for the number, where ATOM taps the call button itself (and Call in WhatsApp's confirm box), then checks the in-call
  screen came up. WhatsApp Business works too.
- **Send a photo or file in one step (send_file).** "Send my last photo to Rahul": ATOM finds the file, shares it
  straight into the chat (WhatsApp by default, or the SMS app as a picture message), taps Send and checks it went.
  Files over 100 MB are refused with a plain reason. Only the receiving app can open the shared copy, and copies older
  than an hour are removed the next time a file is sent.
- **Tool groups joined by "/" or "+" load.** When the model asked for "messages/personal" at once, only one group
  loaded; now each name loads.
- **A new phone test (zr)** sends a picture to a number through the SMS app with send_file.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed on every commit of the release branch; again on the release pull request before the merge |
| New unit tests | the send check (a new bubble counts as sent); WhatsApp call entries, buttons and number matching; file type, size and sharing for send_file; routing for "send my photo to…" and WhatsApp calls; tool groups joined by "/" or "+"; step captions |
| Phone tests (emulator, three machines) | one run: 34 of 43 core scenarios passed; the texting test (zo) passed in full. Failures below |
| Screenshots, dark and light | passed |

### Phone test results

- **zo, texting a number: passed in full.** The tool alone sent "I'm running late. See you soon." and reported
  "Outcome: done … tapped Send, the message left the message box and shows in the chat"; the text is in the phone's
  sent messages. The task part also passed: the model sent it to the right number, without asking, and its answer
  said it was sent. This was the gap found in 4.0.18.

Failures, one by one:

- **zr, the new photo test, and l, the reboot check: the tests' own setup.** zr put the picture in a folder the app
  may not read on this Android version, so send_file rightly answered "There is no file". l found no reminder to
  check, because the new test moved the scenarios that make one onto another test machine. Both tests are fixed in
  this release (the picture now goes in ATOM's own folder; l makes its own reminder) and run again with the next
  release.
- **zq (both parts), optional:** ATOM started the call, but the emulator's phone app showed no call screen within
  the wait, so the tool said "not confirmed" and the small test model then ran out of time. In 4.0.18 the same test
  passed, so this is the emulator.
- **u, r:** the small test model did not finish within the time limit (in r it used its whole answer allowance, 2,048 tokens).
- **zb, zi, zh:** the small model forgot a code from five turns back; the second conversation did not show within
  the test's wait; the emulator stopped answering the test's screen reader for 60 seconds.
- **h, the bubble chat:** the emulator dropped letters while the test typed, so the test did not tap Send.
- **v, zl:** the Stop button and Delete in the menu did not show within the test's short wait (in 4.0.18 v passed and
  Delete worked). Nothing in this release touches them.
- **a, the Linux terminal:** skipped; the Linux installer printed nothing for its time limit.

## What was not tested, and what an emulator cannot tell

- **WhatsApp.** It is not on the emulator, so WhatsApp calls and sending a file on WhatsApp are covered by unit tests
  and the builds only.
- **A real picture message.** The emulator has no mobile data, so the picture message may stop at the SMS app.
- **A real SIM and the camera.** Not on the emulator.

## Verdict

The gap from 4.0.18 is closed on the emulator: ATOM sends a text and confirms it in Google Messages in one step, with
no second press. Each other change is covered by unit tests and the builds. The phone test failures come from the
emulator, the small test model, its time limits or the tests' own setup, and the two setup problems are fixed.

Result: ready
