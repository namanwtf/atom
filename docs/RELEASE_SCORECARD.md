# ATOM 4.0.15 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.15 brings

Three things the owner reported from a real phone after 4.0.14.

### "Hey ATOM" keeps the conversation going

- **What was wrong:** every "Hey ATOM" started a new chat, so a reply to ATOM's question, a correction or "and also..."
  lost everything said before. While a job was still running, a new "Hey ATOM" started a second job instead of
  talking to the first one.
- **Now:** "Hey ATOM" within 10 minutes of the last command continues the same chat (it shows the last messages on the
  panel). While that job still runs, the words go to it, the same way typed input does. "New chat" on the panel starts
  a fresh one. What is on screen is still read and sent with a follow-up, as with a first command.
- When the words go to a job that is using the screen, the panel steps aside at once so it never covers what the job
  reads and taps.

### A fuller, livelier light

- **Before (4.0.14):** a thin rim with a soft glow: the owner found it too mild next to Siri, Gemini and YOYO.
- **Now, while the user talks to ATOM:** a deep aura of colour (about 60 dp plus a wide blur) floods in from every
  edge, thicker in places that drift round the screen the other way to the colours, and three soft pools of colour
  rise from the bottom behind the panel. Both grow as the user speaks. While ATOM thinks in place the aura stays,
  softer, and keeps flowing at half speed for up to 45 seconds, then holds still.
- **Unchanged:** the light while ATOM works on the phone (the run glow) stays thin, so the app it reads stays clear.
  With the answer on screen the light is a faint still line.

### The bar at the top while ATOM works

- **Before:** a 248 dp pill with 13 sp text over a slightly see-through background; its buttons were 40 x 34 dp icons
  without names, and an approval had to fit in the narrow pill.
- **Now:** a solid 340 dp bar, 60 dp tall, with 15 sp text, and round **Talk** and **Stop** buttons (44 dp) right on
  it. Tapped open, it takes the screen's width (up to 440 dp) with 64 dp **Type**, **Talk**, **Pause** and **Stop**
  buttons with their names. Approvals open full width with two 48 dp **Deny** and **Allow** buttons. It stays open 15
  seconds instead of 8.
- **Talk** uses the "Hey ATOM" microphone (shown only while "Hey ATOM" is on); without it, **Type** opens the keyboard.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | on the release pull request run; must pass before the merge |
| New unit tests | "Hey ATOM" continues the last chat; the 10-minute rule and a running job; "New chat" |
| New end-to-end check | in the "Hey ATOM" chat bar task: a second "Hey ATOM" continues the same chat, and "New chat" starts a new one |
| Screenshots, dark and light | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **How the light looks and runs on a real phone.** The aura uses a wide real blur drawn by the phone's graphics chip;
  the emulator draws it in software. Colour, strength and smoothness on the HONOR need a look on the phone.
- **Talk on the bar with a real voice.** The emulator has no microphone; the check drives the same steps through the
  test hook.
- **Battery.** The light now also moves while ATOM thinks in place (at most 45 seconds per command); it is still the
  rest of the time.

## Verdict

The changes are to what the user sees and to which chat a "Hey ATOM" goes to; how a job runs is unchanged. The merge
waits for the release run.

Result: ready
