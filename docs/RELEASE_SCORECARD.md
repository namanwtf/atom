# ATOM 4.0.16 release scorecard

Written for the owner, in plain words. Everything below ran on GitHub's test machines (an Android phone emulator
plus a small AI model running on the same machine), never on a personal computer.

## What 4.0.16 brings

The owner reported that web search often returned nothing.

### What was measured

A new check asks the real search sites from GitHub's machines with three questions ("weather in delhi", "kotlin
coroutines tutorial", "honor magic 7 pro price"), once as ATOM asks, once as a desktop browser and once as a phone
browser:

| Site | As ATOM asked (4.0.15) | As a desktop browser | As a phone browser |
|---|---|---|---|
| DuckDuckGo | 10 results each | 10 results each | bot check |
| DuckDuckGo Lite | 10 results each | bot check | bot check |
| Bing | a page with no results | 10 results each | a page with no results |
| Mojeek | refused (HTTP 403) | refused (HTTP 403) | refused (HTTP 403) |
| Wikipedia | 5 results each | | |

So Bing never gave ATOM results, and the off-screen browser ATOM falls back on (which presented itself as a phone)
got a bot check from DuckDuckGo and an empty page from Bing. When DuckDuckGo's direct answer failed, only Wikipedia
was left, which knows encyclopedia topics but not prices, weather or most pages; for anything else ATOM reported no
results.

### What changed

- **Bing and the off-screen browser now present themselves as a desktop browser**, which got full results above.
  DuckDuckGo's two direct requests stay as they were, since they answer ATOM as it is.
- **A search that finds nothing says why**, site by site: "blocked, or not a results page", "refused (HTTP 403)",
  "no answer in time", "no connection", "no results", "the agent browser: off" or "skipped, out of time". ATOM gets
  this with the "no results" answer and with the "search is unavailable" error, the Wikipedia fallback names what
  failed first, and **Settings > Web search and reading > Test** shows it.
- The check stays in every test run (it never fails the build), so a site that changes is seen early.

## Checks on the release branch

| Check | Result |
|---|---|
| Unit tests, debug and release builds, release-hygiene checks (CI) | on the release pull request run; must pass before the merge |
| New unit tests | each site's reason in a failed search; the reasons with "no results"; the Wikipedia note; Bing's desktop identity |
| Live search check | on the release pull request run; its table is in the build log |
| Screenshots, dark and light | on the release pull request run |

## What was not tested, and what an emulator cannot tell

- **Search from the owner's phone and network.** Sites answer differently by country and network; GitHub's machines are
  in a data centre. If search still fails on the phone, the new message says which site answered what.
- **The off-screen browser with a desktop identity on a real phone.** The emulator check covers the direct requests;
  the browser path needs a WebView with private profiles.

## Verdict

Only how search asks the sites and what a failed search reports changed. The merge waits for the release run.

Result: ready
