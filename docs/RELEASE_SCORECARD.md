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
| Full phone tests (emulator, three machines) | two full runs and one rerun of the failures: 40 of 48 core scenarios passed in the second full run; every 4.0.20 change passed. Details below |
| Screenshots, dark and light | passed |

### The hidden screen with Shizuku, on the emulator (zs)

The test installed Shizuku's published app, started it from the test machine, and allowed ATOM in Shizuku's own
"Allow ATOM to access Shizuku?" box. Then, with the tools alone and no model: Settings opened on a hidden display
(display 2, 720x1600), ATOM read the Settings screen there, the phone's own screen stayed on the home screen, and
closing removed the hidden display. Shizuku was stopped afterwards, so the other tests ran as before.

### Phone test results

- **What 4.0.20 changed passed every time it ran.** zr, sending a photo: send_file opened Google Messages with the
  picture and tapped "Send MMS" itself (the emulator has no mobile data, so the message cannot leave). zs, the hidden
  screen with Shizuku: passed in the second full run and in the rerun. l, the reboot check: passed in both full runs.
  zo, texting a number: passed in both full runs ("Outcome: done", the text is in the phone's sent messages).
- **The first full run was slow.** Two of the three test machines ran the small model at 6 to 14 prompt words a
  second (the third at 17 to 25), and 10 scenarios failed, most by running out of time. The rerun of the failures
  and the second full run passed most of them: s, b, zh, u, zk, zn and zs each passed in at least one of them.
- **Two test fixes:** the share test left text in the message box and the next test typed into the middle of it;
  it now clears the box (zh then passed). When the emulator's system stalled ("System isn't responding"), the Shizuku
  test now waits it out.

Failures in the second full run, one by one:

- **zb, zi:** the small model forgot a code from five turns back (it failed the same way in 4.0.19); asked "Reply
  with just the word TWO", it read "reply" as replying to a notification, and once texted a test number. The next
  version asks before texting anyone the user did not name, and the test now says "say" instead of "reply".
- **zq, optional:** ATOM started the call; the emulator's phone app showed no call screen within the wait, as in
  4.0.19.
- **r, v, zl, zf, zn:** the small model did not finish within the time limit, or a button did not show within the
  test's short wait. Each of them passed in the first full run or in the rerun; nothing in 4.0.20 touches them.
- **a, the Linux terminal:** skipped; the Linux installer printed nothing within its time limit.

## What was not tested, and what an emulator cannot tell

- **The hidden screen on real phones.** Phone makers change how extra screens behave; some apps refuse to run on
  one. ATOM falls back to the main screen with the reason when that happens.
- **A picture message leaving the phone.** The emulator has no mobile data; ATOM attached the photo and tapped
  "Send MMS", but the message cannot go out there.
- **WhatsApp, a real SIM and the camera.** Not on the emulator.
- **How much marks help a model.** The marks are checked by unit tests; the small test model does not read images.

## Verdict

Sending a photo or file, broken in 4.0.19, is fixed and passed on the emulator. The hidden screen now works with
Shizuku, without root, and passed in full. Each other change is covered by unit tests and the builds. The remaining
phone test failures come from the slow emulator, the small test model and its time limits; each failing scenario
either passed in another run or failed the same way in 4.0.19.

Result: ready
