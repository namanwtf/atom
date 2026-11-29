# ATOM 4.0.10 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer. Links go to the runs.

## What 4.0.10 brings

ATOM now checks its own work and always tells you how a task went, so it stops going silent. It also shows where it
taps, and the screens line up more evenly. (#55, #77, #72, #78, #76)

- **ATOM checks its own work.** After each tap, scroll or swipe it looks at the screen twice, a moment apart, before
  and after, and only counts a change at the thing it touched. If a tap does nothing it quietly tries another way,
  and it only says "done" when something really happened; otherwise it says "submitted, unconfirmed" rather than
  claim a false success. At the end it weighs the result against what you asked and says Verified, Not verified or
  Failed. (#55)
- **Every task ends with an answer.** This is the fix for what you saw: ATOM working through dozens of steps and then
  stopping with no word of why. Now every run finishes with a sentence — what it did, or, if it was stopped or could
  not finish, what it managed and what it could not confirm. (#77)
- **It stops on the impossible.** On a request a phone cannot do, ATOM takes stock as it goes and stops with a plain
  reason instead of tapping in circles. (#77)
- **A clearer working sign.** The spinning ring that looked like a loading spinner is now a small gauge that fills as
  the task uses its thinking room, so "working" no longer looks like "stuck". (#77)
- **See where ATOM taps.** A small light slides to each button just before ATOM taps it, so you can follow along. (#72)
- **Evener look.** Buttons and cards share one size across the app, so screens line up neatly — starting with the
  Scheduled Tasks screen you flagged. (#78)
- **The right chat opens.** When ATOM needs you, or finishes in the background, tapping the notification now opens the
  conversation it is about, not the last screen you were on. (#76)
- **"What was my last notification" just works.** ATOM used to give up on this if it could not name an app; now it
  reads all your notifications when no app is named, and falls back to all of them if the app it guessed is not
  installed, instead of stopping. (#79)

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | the CI run on the last commit of the release pull request (the merged code plus this file) must pass before the merge; each part (#55, #77, #72, #78, #76) passed CI on its own pull request before it went in |
| Screenshots, dark and light | pass on each part before merge — the even buttons and cards (#78) checked in dark and light, the working gauge and the tap light (#77, #72), the verify states (#55) |
| Side-by-side comparison | not a release gate |
| End-to-end tasks | the release code was exercised on the merged branch across two runs on a slow test machine (the model at 2–3 tok/s, well under half its usual speed): a broad run ([46256041485](https://github.com/namanwtf/atom/actions/runs/46256041485)) and a rerun of the tasks the slow machine had run out of time on ([46264703214](https://github.com/namanwtf/atom/actions/runs/46264703214)). Across the two, these passed: start, Do Not Disturb, make a scheduled task, browser open-and-read (two forms), run a shell command, both "did the tap take effect" checks, the tap light (also on [46251585731](https://github.com/namanwtf/atom/actions/runs/46251585731)), the scheduled-tasks screen, the conversation list, the "Hey ATOM" overlay and the final-answer check. The notification fix was confirmed on its own branch: the "what was my last notification" task now answers ([46268581690](https://github.com/namanwtf/atom/actions/runs/46268581690)) |

## End-to-end tasks that did not pass

| | Task | Why |
|---|---|---|
| a | Write and run a small script in the terminal | the emulator cannot run Linux-under-translation on its chip; skipped every release since 4.0.5 |
| s | "Hey ATOM" chat bar, with a follow-up question | the model was still writing its second answer when the test's wait ran out on the slow machine; the same task passed in 181 s on a normal-speed machine ([46246526933](https://github.com/namanwtf/atom/actions/runs/46246526933)) |

The first broad run also showed the "what was my last notification" task giving up — the small model named an app that was
not there and the read failed. That was not new in 4.0.10 (the notification code was untouched by this release's changes);
#79 in this release fixes it, and the task passes with the fix.

## What was not tested, and what an emulator cannot tell

- Verify adds a short wait after each action (about 0.6 s for the second look); a tap that changes nothing can take
  up to about 6–7 s before ATOM moves on. This is the cost of never claiming a false "done".
- Resumable Linux install (picking up a half-finished Linux setup) is checked by unit tests only; it needs a real
  phone to prove end to end.
- Smoothness and battery of the moving tap light on a real phone. It shows only during a tap.
- Whether HONOR phones drop the old app's cached notification icon (outside ATOM's control; a restart usually fixes it).

## Verdict

Everything new in 4.0.10 builds and passes its unit tests, including the new test for the notification read. On the
test machines every task passed except the terminal task the emulator cannot run, and one "Hey ATOM" follow-up that
only ran out of time because the machine was at about a third of its usual speed — it passed on a normal machine. The
task where ATOM used to go silent and the one where it used to give up ("what was my last notification") both end with
an answer now. Not proven on the test machines, as in earlier releases: real glass blur, and smoothness and battery on
a physical phone.

Result: ready
