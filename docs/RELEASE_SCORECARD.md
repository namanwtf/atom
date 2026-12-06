# ATOM 4.0.14 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.14 brings

Two things the owner reported from a real phone: the light around the screen looked dull, and "Hey ATOM" was hit
and miss.

### "Hey ATOM" reliability

- **What was wrong:** the wake-word model was calibrated and tested to fire when one 80 ms score reaches 0.5
  (training/wakeword/README.md: 0.90 of quiet and 0.79 of noisy held-out "hey atom" clips, 0.22 false wakes per
  hour). The app required two such frames in a row, which is stricter than what was tested, so a short or quieter
  "Hey ATOM" whose score peaked for one frame was dropped.
- **Now:** one frame fires, as tested, with the same 2 s cooldown.
- **New "More sensitive" switch** (off by default): uses the model's measured sensitive point, 0.21: recall 0.97
  quiet and 0.88 noisy, about 1.1 false wakes per hour of speech, and "hey Adam" wakes it most of the time.
- **Why it went quiet with the screen on:** it paused for battery saver, for a battery under 20 %, and whenever any
  other app had a microphone capture open, even one Android was silencing. A failed microphone open waited for some
  unrelated phone event (like the screen turning off) before trying again, so it could stay deaf for a long time.
- **Now, with the screen on:** only a call, another app really recording, or a hot phone pause it. A failed open is
  retried after 2, 5, 15 and then every 30 seconds. The speech gate in front of the model opens at 6 dB above room
  noise instead of 9.5 dB (the model was trained down to 5 dB), so it hears you over a fan or TV more often.
- **Still true:** on battery, "Hey ATOM" only listens while the screen is on (to save battery), unless "Listen with
  the screen off" is on. While charging it listens with the screen off too.

### The edge light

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
| New unit tests | the colours' turn round the edge, the voice swell rising and fading, one-frame wake trigger, when Hey ATOM pauses |
| Screenshots, dark and light | on the release pull request run |
| End-to-end tasks, including the "Hey ATOM" overlay scenarios | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **How it looks on a real phone.** The glow uses a real blur drawn by the phone's graphics chip; the emulator draws
  it in software. Colour, brightness and smoothness on the HONOR need a look on the phone.
- **Real voices.** The wake model was trained and measured on synthetic voices only; how often it hears a real
  voice, accent and room can only be told on a phone. The trigger change matches the measured rule; no new numbers
  were measured for it.
- **Battery.** With the speech gate opening a little more easily, the wake model runs a bit more often in a noisy
  room while the screen is on. The colours move only while ATOM is listening (at most 10 seconds at a time); the light is still the
  rest of the time, as before.

## Verdict

The edge light is a visual change; the wake change moves the app to the rule the model was tested with. The merge waits for the release run.

Result: ready
