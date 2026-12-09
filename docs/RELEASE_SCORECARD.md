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
| Unit tests, debug and release builds, release-hygiene checks (CI) | run on every commit of the release branch; again on the release pull request before the merge |
| New unit tests | the send check (a new bubble counts as sent); WhatsApp call entries, buttons and number matching; file type, size and sharing for send_file; routing for "send my photo to…" and WhatsApp calls; tool groups joined by "/" or "+"; step captions |
| Phone tests (emulator, three machines) | run on the release pull request; results below |
| Screenshots, dark and light | run on the release pull request |

### Phone test results

To be filled in from the run on the release pull request.

## What was not tested, and what an emulator cannot tell

- **WhatsApp.** It is not on the emulator, so WhatsApp calls and sending a file on WhatsApp are covered by unit tests
  and the builds only.
- **A real picture message.** The emulator has no mobile data, so the picture message may stop at the SMS app.
- **A real SIM and the camera.** Not on the emulator.

## Verdict

To be written after the phone tests.

Result: pending
