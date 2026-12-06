# ATOM 4.0.14 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.14 brings

A new look for the light around the screen, asked for by the owner after seeing it on a real phone.

- **Before:** a wide grey-blue frame drawn as 18 stacked bands. Over a colourful wallpaper it looked muddy, and the
  bands showed as visible steps at the top of the screen. Two "comets" ran round it while listening.
- **Now:** a thin bright rim in flowing colour (cyan, blue, violet, pink, amber) that follows the phone's rounded
  corners, with one soft blurred glow spilling inward. While ATOM listens the colours turn slowly round the edge and
  the glow swells as you speak. The comets and the inward ripples are gone.
- The same light is used while ATOM works on your phone and when the assistant opens, so the hand-over between them
  has no seam. Paused still shows the plain amber line.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | on the release pull request run; must pass before the merge |
| New unit tests | the colours' turn round the edge, and the voice swell rising and fading |
| Screenshots, dark and light | on the release pull request run |
| End-to-end tasks, including the "Hey ATOM" overlay scenarios | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **How it looks on a real phone.** The glow uses a real blur drawn by the phone's graphics chip; the emulator draws
  it in software. Colour, brightness and smoothness on the HONOR need a look on the phone.
- **Battery.** The colours move only while ATOM is listening (at most 10 seconds at a time); the light is still the
  rest of the time, as before.

## Verdict

A visual change only; the listening, running and hand-over logic is unchanged. The merge waits for the release run.

Result: ready
