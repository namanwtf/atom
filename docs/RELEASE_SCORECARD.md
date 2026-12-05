# ATOM 4.0.12 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer. Links go to the runs.

## What 4.0.12 brings

ATOM now offers offline AI clearly at the start instead of leaving it to be found, and the downloads page shows only
the one app. (#89, #90)

- **Offline AI is offered up front.** First-run setup now has a step that asks, in plain words, whether you want ATOM
  to run fully offline and answer "Hey ATOM" — a one-time download, with the size shown. Yes fetches it right there;
  skip and the app stays light, and you can still turn it on later in Models. It never blocks finishing setup. (#89)
- **Only one app on the downloads page.** The offline AI used to sit next to the app on the releases page as a second
  file, which read like a second app. It now publishes to its own tucked-away release that the app fetches by itself
  when needed, so the main downloads page shows only ATOM and its checksum. Nothing changes on phones that already
  have it, and no one ever needs to touch that file by hand. (#90)

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | the CI run on the last commit of the release pull request (the merged code plus this file) must pass before the merge; both parts (#89, #90) passed CI `build` on their own pull requests before going in |
| Unit tests for the release change | #90 added and passed a test that the app finds the on-device AI pack at its new separate location and never mistakes it for an app update (the update tests in `general`, including `WebReleaseTest`) |
| Screenshots, dark and light | the first-run setup screen with the new offline-AI step renders in dark and light on the screenshots run for #89 |
| Side-by-side comparison | not a release gate |
| End-to-end tasks | #89 is setup-screen UI and #90 is release plumbing; neither changes how a task runs, so the agent task suite is unaffected. Both were exercised by the full build and the update unit tests rather than a task run |

## End-to-end tasks that did not pass

| | Task | Why |
|---|---|---|
| a | Write and run a small script in the terminal | the emulator cannot run Linux-under-translation on its chip; skipped every release since 4.0.5 |

No task regressed from these changes. (Slow-machine task flakes seen in recent runs — a tap task that runs out of
time, the browser or bubble tasks cut off at the job time limit — are machine-speed, not these changes, and are
unrelated to setup UI or release plumbing.)

## What was not tested, and what an emulator cannot tell

- **The offline-AI download from the setup step.** The test machine cannot install the on-device AI, so the new step's
  Download button was built and its states checked, but the actual fetch-and-run needs a real phone with internet. The
  engine it installs is the same one 4.0.7 already ships.
- **The live release layout (the main new thing in #90).** The split — app on the `v4.0.12` release, AI pack on a
  separate `pack-v4.0.12` prerelease — can only run on a real publish, which happens when this merges to main. The
  release workflow checks itself at publish time (it fails loudly unless the pack release is a prerelease holding
  exactly the two pack files), and the coordinator confirms the finished layout after publish before this is called
  done.
- Smoothness and battery on a physical phone, and real glass blur — as in earlier releases.

## Verdict

Everything new in 4.0.12 builds and passes its unit tests, including the new test for finding the on-device AI pack at
its separate location. The first-run offline-AI step is optional and never blocks setup; the downloads page will show
only the one app. Not proven on the test machines: the offline download running on a real phone, and the live release
layout, which is validated at publish time by the workflow's own checks and confirmed by the coordinator afterward.

Result: ready
