# ATOM 4.0.13 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer. Links go to the runs.

## What 4.0.13 brings

A bug-fix release. Five separate reviews read the whole app fresh: the agent and models, the screens, phone control
and automations, voice and overlays, and the browser, terminal and updater. About 30 real bugs were found, and each
was checked against the code before it was fixed. (#92 to #97)

- **Privacy and voice (#97).** "Hey ATOM" on a locked phone keeps the words and asks you to unlock instead of running
  the command. "Turn off" on the listening notification stays off, and the Settings switch shows it. Spoken answers
  stop when the panel closes or a new command starts. The talk-over mic in audio chat closes when ATOM stops speaking.
  On a locked phone, a finished assistant answer is no longer read aloud over the lock screen.
- **Nothing typed is lost (#93).** Chat drafts survive leaving the chat; scheduled-task edits survive rotation. Setup
  respects "listen while charging", doesn't offer a download while it is still checking, and offers a retry when the
  size lookup fails. The cloud-fallback row no longer reads "None" when one is set.
- **Saved keys (#94).** A passing keystore error no longer deletes saved keys, and the vault never replaces its own
  encryption key by mistake. Two on-device models can no longer both be loaded at once (that leaked memory); the
  second one asks to wait instead. Edit and regenerate right after a run ends now always start.
- **Smart routing (#95).** Follow-ups ("Continue", "yes") keep the task's model; an on-device pick that can't run now
  gives way to the other model instead of failing; voice, bubble and scheduled runs use Smart unless their role has a
  model set; sending isn't blocked by the default model when Smart picks.
- **Phone control (#96).** Background-screen taps use one coordinate space; a busy timed rule moves to its next slot
  instead of waking the phone every half second; unchanged notification reposts don't fire rules twice; stale element
  ids are refused; one run can't release another's background screen; firewall changes are verified per network.
- **Terminals and updates (#92).** The agent can only use its own terminal sessions. The update and offline-AI backup
  path (used when GitHub limits requests) now measures files with a method GitHub answers.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | each of #92 to #97 passed CI `build` on its own pull request; the release pull request's CI run checks them all together and must pass before the merge |
| New unit tests | follow-up routing (#95), keystore error handling (#94), size probe header parsing (#92), agent-only terminal sessions (#92), outline coordinates, busy time rules, notification reposts, display leases, firewall scopes (#96) |
| Screenshots, dark and light | on the release pull request run |
| End-to-end tasks | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **Voice on a locked phone.** The emulator has no microphone or lock-screen voice path. The "unlock to continue" flow
  was built and compiled; whether the unlock prompt appears at once with the screen off needs a real phone. Your
  words are kept either way, and nothing runs until you send.
- **Keystore glitches.** These are rare platform errors that an emulator doesn't produce; the handling is covered by
  unit tests.
- **The GitHub-busy backup path.** Checked by hand against the live 4.0.12 files (GitHub answered with the size), and
  by unit tests; a real rate limit wasn't forced.
- Smoothness and battery on a physical phone, and real glass blur, as in earlier releases.

## Verdict

Every fix passed its own build and unit tests. The release run checks them together, plus the screenshots and
end-to-end tasks, and the merge waits for it.

Result: ready
