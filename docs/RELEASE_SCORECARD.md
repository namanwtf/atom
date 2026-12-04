# ATOM 4.0.11 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer. Links go to the runs.

## What 4.0.11 brings

ATOM now picks a cheaper or on-device model for easy tasks and your strong model for hard ones — decided up front, not
after a weak model fails — and the home screen is personal, built from how you actually use your phone instead of a
fixed list. (#83, #84, #85, #86)

- **Smart model routing (you turn it on).** In Settings > Models > Smart model you pick two models: a light one for
  easy work (your on-device Qwen if you have it installed, so it is free and private) and a strong one for hard work
  (Claude, DeepSeek Pro, whatever you choose). ATOM then reads each request before it starts and sends it to the right
  one — a quick "set an alarm", "what's the weather", "read my messages" goes to the light model; coding, sending a
  message or email, money, deleting things, or anything that looks big and multi-step goes straight to the strong one.
  It is off until you switch it on, so nothing changes for you until you want it to. (#83, #84)
- **The pick happens first, not after a failure.** You asked that ATOM not waste time letting a weak model stumble and
  only then switch. It doesn't: the choice is made from the request itself before the task runs. (#83, #84)
- **A personal home.** The welcome screen no longer shows a fixed list (the old "Open WhatsApp" and friends). It now
  builds its suggestions from your own phone — your most-used app, the chat you were last in, the time of day — and
  never suggests an app you don't have installed or guesses a task you never do. If it can't read your usage yet, it
  falls back to a few plain, useful actions. (#86)

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | the CI run on the last commit of the release pull request (the merged code plus this file) must pass before the merge; each part (#83, #84, #85, #86) passed CI `build` on its own pull request before it went in |
| Screenshots, dark and light | pass — the personal home renders in dark and light on the dynamic-home run ([47415584043](https://github.com/namanwtf/atom/actions/runs/47415584043)); the Smart model settings screen was added with its own screenshot route (#85) |
| Side-by-side comparison | not a release gate |
| End-to-end tasks | Smart routing was exercised end to end on a slow test machine ([47415287164](https://github.com/namanwtf/atom/actions/runs/47415287164)): an easy request ("how much storage is free?") was routed to the light model and a hard one ("write a poem") to the strong model, proving the routing logic on the running app. The home change was run across the full task suite ([47415584062](https://github.com/namanwtf/atom/actions/runs/47415584062)); the three tasks that did not pass there were re-run on their own and are explained below |

## End-to-end tasks that did not pass

| | Task | Why |
|---|---|---|
| a | Write and run a small script in the terminal | the emulator cannot run Linux-under-translation on its chip; skipped every release since 4.0.5 |
| p1 | Show where ATOM taps | the small test model did not manage to tap within the time budget on the slow machine ("0 taps"). This is a machine-speed flake, not the home change: the same task **fails** on a branch without the home change and **passes** on another ([46956013036](https://github.com/namanwtf/atom/actions/runs/46956013036)), and the task never touches the home screen |

The first full home run was also cut off at the job time limit, which made the browser task (b) and the floating-bubble
task (h) show as failed. Both **passed** on a focused re-run ([47435852307](https://github.com/namanwtf/atom/actions/runs/47435852307)):
b in 353 s, h in 543 s. Neither task uses the home screen; they failed the first time only because the whole run ran out
of time on the slow machine.

## What was not tested, and what an emulator cannot tell

- **The on-device engine in Smart routing.** The test machine cannot install an on-device AI model, so in the test the
  "light" slot was a second cloud model. The routing *decision* (easy → light, hard → strong) is proven; the on-device
  model actually serving the light slot is not exercised in CI and needs a real phone — the engine it uses is the same
  one 4.0.7 already ships and runs offline.
- **The personal home on a real phone.** On the test machine there is no app-usage history and a fresh install, so the
  home shows its fallback actions. The "your most-used app / your last chat" chips need a real phone with usage access
  to show; the builder that produces them is covered by unit tests (#86).
- Smoothness and battery on a physical phone, and real glass blur — as in earlier releases.

## Verdict

Everything new in 4.0.11 builds and passes its unit tests (the routing classifier against a 35-case labelled set, the
home builder against its own tests). Smart routing is off until you turn it on, so it changes nothing for anyone who
doesn't. On the test machines the routing decision was proven on the running app, and the personal home builds and
renders in dark and light. Every task passed except the terminal task the emulator cannot run and one tap task that
ran out of time on the slow machine — a flake that shows on branches without this release's changes too. Not proven on
the test machines: the on-device model serving the light slot, and the home's personal chips, both of which need a real
phone.

Result: ready
