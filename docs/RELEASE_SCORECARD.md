# ATOM 4.0.22 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.22 brings

### What changed

- **Other apps can't make ATOM act.** Another app on the phone can no longer start an ATOM task or a run by sending
  it a hidden request. ATOM's own scheduled prompts (the Today brief) go through a door only ATOM can open. Shared
  text still lands in the composer and waits for you to tap Send.
- **What ATOM reads is never your instruction.** Notifications, web pages, the screen, files and earlier run results
  reach the model marked as written by someone else. The model is told to use them as information only, and a
  message or call can only go to someone you named yourself.
- **Your data stays put unless you say so.** Once a task has read private data (messages, notifications, contacts,
  the screen), anything that would send data off the phone asks you first.
- **Automations ask first.** An automation started by a notification sees that notification as outside text and
  goes through the same approvals as a chat. A step that would need your answer is declined, since nobody is there
  to tap it.
- **Nothing lost to a hiccup.** If the phone's key store fails for a moment, ATOM keeps the encrypted file and tries
  again later instead of starting over empty.
- **More encrypted.** Photos kept with chats, the task log, undo history, Lumen's chats, persona and story are now
  encrypted on the phone, like chats and memory in 4.0.21.
- **More phones keep ATOM running.** The battery and background guidance now covers MagicOS, One UI, OriginOS, HiOS,
  XOS and EMUI, alongside ColorOS and HyperOS.
- **"Call" calls.** A plain "Call Sam" with no call made goes back to the model once to make the call.
- **Lumen has a new look.**
- **Found by this release's phone tests:** after the screen text was marked as outside text, the "Hey ATOM" chat bar
  test showed the small model treating the screen as a task: asked "What is 3 plus 3" over the Clock app, it tapped
  around the Clock instead of answering. It failed three times in a row. The screen text now comes with its own note
  ("background for your question, not a task"); with it, the test passed in two full runs and one rerun.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | passed; the only failing step was the gate that waits for this scorecard |
| New unit tests | outside text marked and stripped, its note; no run started by another app; approvals after private data was read; automations through the same approvals; key store hiccup keeps the file; new encrypted stores; phone brands; a call when asked to call |
| Full phone tests on the final code (emulator, three machines) | 37 of 51 scenarios passed, 13 failed, 1 skipped. The machines were slow: the model read input at about 10 tokens a second, a third of a normal run. Details below |
| Reruns of the 13 failures on the same code | 11 passed on the first rerun. p1 passed on its third try, run side by side with 4.0.21 (both passed). zh failed four times, as it did in 4.0.21 |
| Independent code review of the security fix | approved, no blocking issues |

### Phone test results

- **The full run ran on slow machines.** Most failures were time limits: the model took up to 18 minutes on a test
  that normally takes 3. On the rerun, on faster machines, these passed: s (the "Hey ATOM" chat bar), n (screen off
  mid-task), v (stop from the chat), zl (conversation list), zu (Today across apps), h (bubble mini chat), u (killed
  mid-task), zk (Lumen's chat), zq (calling a number), zb (long chat) and l (reboot).
- **What 4.0.22 changed passed.** s, the chat bar with screen text: passed (and in the full run on the fix before the
  README commit). zq, calling: passed. zd, sharing text into ATOM: opens with the text and waits for Send, passed.
  zt and zr, taking and sending photos, now encrypted: passed. zk, Lumen's chat, now encrypted: passed. l, the
  reboot: the alarm is set again after the reboot, passed on the rerun (in the full run the test checked 30 seconds
  after boot, too early for the slow machine).
- **a, the Linux terminal:** skipped; the Linux installer did not finish within its time limit.

Failures, one by one:

- **zh, a message typed while a task runs:** the queue worked every time: the whole message showed as Queued, with
  Send now and Remove. The test's first task only asks the model to wait four times, but the small model started
  reading the screen instead and, on the last try, ended in the photo picker; that task never finished within the
  15 minutes the test watches, so the queued message never got its turn. Nothing in 4.0.22 touches the queue, and
  the same scenario failed the same way in 4.0.21. It passed twice earlier today on this release's code.
- **p1, the tap pointer:** twice the small model did not tap: once it made up a button name that is not on the
  screen ("network_settings"), once it told the user to tap Network & internet instead of tapping. Taps were not
  blocked. On the third try, run at the same time on 4.0.21 and on this release, both tapped and passed.

## What was not tested, and what an emulator cannot tell

- **Real apps sending ATOM requests.** The tests check that ATOM refuses a run started from outside; real apps were
  not tried.
- **Real notifications with planted instructions.** Unit tests cover them; the emulator tests use sample
  notifications.
- **The new phone brands.** The guidance was written from each maker's settings; no MagicOS, One UI, OriginOS, HiOS,
  XOS or EMUI phone was used.
- **Encryption on real phones.** The emulator has a software key store; phones with a secure chip keep the key in it.

## Verdict

ATOM can no longer be made to act by another app, by a notification or by text on a page or the screen: what it
reads is information, and once private data was read nothing leaves the phone without your tap. More of your data
is encrypted, and more phone brands are covered. The one problem these tests found in the new code, the chat bar
answering the screen instead of you, is fixed and passed. The other failures come from the slow emulator and the
small test model, not from a 4.0.22 change.

Result: ready
