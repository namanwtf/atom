# ATOM 4.0.9 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer. Links go to the runs.

## What 4.0.9 brings

A "Hey ATOM" panel that moves, looks like the app, and stays until you close it, plus updates that get past GitHub's
limit. (#42)

- **A light that moves.** While listening, two bright comets chase each other round the screen edge (one lap every
  2.8 s), each with a blue bloom and a white-hot core, and every syllable sends a wave in from the edge. It runs only
  while listening; "Remove animations" keeps a still border.
- **Frosted glass.** The panel is a window of its own that blurs what is behind it (Android 12 and later) under the
  app's glass colour, a little denser because it can sit over anything. Without blur (battery saver, some phones) it
  is nearly solid so text stays readable.
- **The chat stays.** After the answer, or "Didn't catch that", the panel stays with the conversation's last turns,
  "Open in ATOM" and the type bar, until Back, a swipe down, a tap outside, the X or the screen turning off. Closing
  never stops a run; the X stops one that is working. No timer runs while it is open.
- **Updates past the limit.** GitHub's API allows 60 checks an hour per address, and a VPN shares one address, so the
  owner's phone saw "GitHub rate limit reached" for the update and the on-device pack. When the API says no, ATOM now
  reads the release from github.com itself; every download is still checked against its SHA-256 file and the signing
  key.
- **ATOM in capitals** under the app icon, in the side menu, in About and in release titles.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | pass on a437a8e, the release code ([run 46164742442](https://github.com/namanwtf/atom/actions/runs/46164742442)), including the new tests for the update route; only Release readiness held the pull request until this scorecard |
| Screenshots, dark and light | pass on 4c389a0 ([run 46153920735](https://github.com/namanwtf/atom/actions/runs/46153920735)), with four frames of the moving light, the multi-turn panel and the glass over a busy wallpaper; the commits after it change the update check, names and the test workflow, not the screens |
| Side-by-side comparison | not a release gate |
| End-to-end tasks | full run on 4c389a0 ([run 46153920772](https://github.com/namanwtf/atom/actions/runs/46153920772)) reached its 2-hour limit after 17 scored tasks on a slow runner (the model at 2.3 tok/s, under half the usual); 12 passed. A rerun of r and s alone was started on dd4105a ([run 46164551810](https://github.com/namanwtf/atom/actions/runs/46164551810)); the release did not wait for it, after the owner had waited more than six hours |

## End-to-end tasks that did not pass in the full run

| | Task | Why |
|---|---|---|
| a | Write and run a small script in the terminal | emulator limit, as in every release since 4.0.5 |
| e | Create a scheduled task | the model ran out of its 480 s on the slow runner |
| m | Run a shell command | the model's answer left out the output; passed on 0b138f4 |
| r, s | "Hey ATOM" overlay and chat bar | the model was still working on its answer when the test's wait ended; every overlay check passed (wake, the light and panel windows, live words, run in place with the screen, staying open on a miss, Back and close remove it) |

On 0b138f4, the run before, r failed only because the test looked for the card's window by a title Android does not
show for dialog windows; the card now sets that title itself and r reads the overlay's own state. s passed there.

## What was not tested, and what an emulator cannot tell

- Real blur: the emulator says blur is available but draws none, so the screenshots show the tint alone.
- Smoothness and battery of the moving light on a real phone. It runs only while listening (at most 10 s per wake).
- The website route for updates against GitHub itself; unit tests check the release it builds and that only this
  repository's download links are used.
- Whether HONOR phones drop the old app's cached notification icon (outside ATOM's control; a restart usually does).

## Verdict

Everything new in 4.0.9 builds and passes its unit tests. In the full end-to-end run every "Hey ATOM" check that
does not wait on the model passed; the misses were the slow runner's model running out of time and the emulator's
Linux limit. Not proven on CI: the answer appearing in the new panel on that slow runner (it did on 0b138f4, the run
before), real blur, and the website update route against GitHub itself.

Shipped without the r and s rerun after a day of reruns; the owner: "you are making the update now for more than 6 hours".

Result: ready
