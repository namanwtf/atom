# ATOM 4.0.20 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.20 brings

### What changed

- **Sending a photo or file works.** In 4.0.19 "send my photo to…" failed before the chat app opened: Android could
  not find which of ATOM's folders it may share ("Missing FILE_PROVIDER_PATHS"). Both of ATOM's file-sharing entries
  now declare their folders, so sharing a generated image or a browser file is fixed too. Once that worked, Google
  Messages crashed reading the photo: it reads the file after the share screen has closed, when Android's one-time
  permission has ended. The chat app now gets its own read permission to the copy (copies are deleted after an hour).
  Both were found by the new photo test.
- **The hidden screen without root.** ATOM could already run a task in another app on a hidden screen while the user
  keeps using the phone, on rooted phones. It works through a handful of shell commands (start an app on a given
  screen, tap and type on it). Shizuku, a free app that runs commands with the phone's own debugging rights, can run
  the same commands without root, so the hidden screen now works with Shizuku too. With Shizuku it only switches on
  when the user turns on **Settings > Tools > Background virtual display** themselves: it is new and phones differ.
  The switch now shows off until it can act, instead of on and doing nothing.
- **Settings runs on the hidden screen.** ATOM took the Settings app for a home screen (Settings carries a stand-in
  home screen used only while the phone starts) and refused to move it; it no longer does.
- **Screenshots with marks.** When the model asks for a screenshot, each element of the screen read is drawn as a
  thin box with its id ("n12"), and a light grid is labelled in screen pixels. A model that reads images can tap an
  unlabelled icon by its id, and on games, maps or drawings (no outline to read) it taps by the grid's numbers.
  marks=false gives a clean image.
- **Two test fixes from 4.0.19:** the photo test puts its picture in ATOM's own folder, and the reboot check makes
  its own reminder. Both ran: the reboot check passed, and the photo test found the two bugs above.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | run on every commit of the release branch; again on the release pull request before the merge |
| New unit tests | the marks drawn on a screenshot (which elements, the grid spacing, the note); the hidden screen's routing with root or Shizuku |
| Targeted phone tests on the branch (zs, zr, l) | the hidden screen with Shizuku passed in full (below); the reboot check passed; the photo test found two bugs, fixed and run again |
| Full phone tests (emulator, three machines) | run on the release pull request; results below |
| Screenshots, dark and light | run on the release pull request |

### The hidden screen with Shizuku, on the emulator (zs)

The test installed Shizuku's published app, started it from the test machine, and allowed ATOM in Shizuku's own
"Allow ATOM to access Shizuku?" box. Then, with the tools alone and no model: Settings opened on a hidden display
(display 2, 720x1600), ATOM read the Settings screen there, the phone's own screen stayed on the home screen, and
closing removed the hidden display. Shizuku was stopped afterwards, so the other tests ran as before.

### Phone test results

To be filled in from the run on the release pull request.

## What was not tested, and what an emulator cannot tell

- **The hidden screen on real phones.** Phone makers change how extra screens behave; some apps refuse to run on
  one. ATOM falls back to the main screen with the reason when that happens.
- **A picture message leaving the phone.** The emulator has no mobile data; ATOM attached the photo and tapped
  "Send MMS", but the message cannot go out there.
- **WhatsApp, a real SIM and the camera.** Not on the emulator.
- **How much marks help a model.** The marks are checked by unit tests; the small test model does not read images.

## Verdict

To be written after the phone tests.

Result: pending
