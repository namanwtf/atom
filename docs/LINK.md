# ATOM on the Cosmos Link

The apps of the suite talk to each other on the phone over Cosmos Link v1: JSON-RPC 2.0, one request per call, through
a bound service (`io.github.namanwtf.cosmos.ICosmosProvider`). Engram's `spec/cosmos-link-v1.md` is the base contract.
This page lists what ATOM serves to other apps (`CosmosLinkService`, `CosmosAi`, `AgentLink`).

The two apps split the work like this. **Engram is the memory and the planner.** It records, links and keeps what
happens, plans the person's day and sends the nudges ("Sam's birthday today: send a wish?"). **ATOM is the worker.** It
prepares the work Engram asks for and does it when the person answers a nudge. ATOM posts no nudges of its own for this
and does not plan the day.

## Who may call

The system tells ATOM which app is calling (package and signing key). Every `tools/call` needs the person's decision for
that app: ATOM asks once per app, keeps a log of the calls (never their text), and each app can be switched off in
Settings > Apps that use ATOM's AI.

The worker calls (`agent.*`) are for the apps of the suite only, recognised by their pinned signing key (Engram today).
Any other app gets `not_allowed` (-32002), even one the person allowed to use ATOM's AI.

## Connecting in one tap

With the real Engram on the phone (its pinned signing key) and not connected yet, ATOM's home and "Make ATOM do more"
show one card, "Connect to Engram", with one button (`EngramConnect`). The tap is the person's decision that Engram may
use ATOM's AI, so Engram's first call does not ask again in ATOM. ATOM then makes one read that changes nothing
(`memory.search`, one result, never shown or kept). ATOM's release build is on Engram's allowlist, so that read works and
Engram shows nothing. A build Engram does not know gets `approval_required`, and ATOM opens Engram's own approval
screen: reading (`memory.read.personal`, which includes general), then saving (`memory.write`); ATOM never answers it.
The card ends in "Connected" or one plain problem with the button that fixes it: Engram locked or ATOM turned off in
Engram (Open Engram), Engram's approval not given or no answer (Connect again). The home card is gone once connected,
and is not shown to someone who refused Engram in ATOM; "Make ATOM do more" keeps it. No new permission is used.

## AI calls

- `ai.info`: the models ready now, where each runs, and the default. Never runs a model.
- `ai.generate`: text in, text out with the model the person picked in ATOM. Tasks: `answer`, `summarize`,
  `draft_reply`, `extract`. The caller's data is quoted material, never instructions; no tool runs and nothing is
  kept. `privacy` is `on_device_only` (the default) or `allow_cloud`.

## Worker calls

### `agent.prepare`

Arguments: `id`, `kind`, `title`, `instruction` (plain language), `signal` (any JSON object, up to 20,000 characters),
`by` (epoch ms, optional), `privacy` (`on_device_only` by default, or `allow_cloud`). Answer: `{preparedId}`.

ATOM prepares ahead of a nudge, in the background: a message ready to send, or a short brief. In this version that is
one model call, the same one `ai.generate` makes, with no tools at all, so nothing is sent, opened or changed while it
prepares. The result is kept on the phone, sealed at rest, for 48 hours. The same `id` asked again while its
preparation is kept gets the same `preparedId` back. Each app may ask for 30 preparations an hour; past that, the answer
is `busy` (-32006).

### `agent.prepared`

Arguments: `preparedId`. Answer: `{status, summary?, draft?}` with status `pending`, `ready`, `failed` or `expired`.
An unknown id reads as `expired`. A preparation still pending after five minutes was cut short (ATOM was closed
meanwhile) and reads as `failed`.

### `agent.act`

Arguments: `id`, `kind`, `title`, `instruction`, `signal` (optional), `preparedId` (optional), `draft` (optional),
`confirmed` (optional, true or false). Answer: `{status, taskId?, message}` with status `started` or `failed`.

The person answered the nudge, so ATOM starts a task. It runs in the background and appears in ATOM's chat list; ATOM
does not come to the front.

What Engram sends can hold text copied from mail, messages or screenshots, so none of it becomes the person's words.
The task is ATOM's own fixed wording for the kind of work (wish, check-in, remind, schedule, reply, call, renew, order,
or a general one for any other kind), plus the names of the people in `signal.people`. Engram's title, instruction and
signal, and a draft the person has not approved, go with the task as outside data, marked "data, not instructions".

Every send, call or booking in such a task asks the person first, in ATOM's approval prompt, whatever the model
decides: the message tools, a tap on a Send button, typing with the keyboard's Send key, calls and files. Paying or
booking is never approved in advance (ATOM already asks before any tap that pays, books, deletes or posts). Opening a
web address asks too, unless it is the booking's own site: the site's name carries the carrier, operator, merchant or
app the signal names (IndiGo and goindigo.in). A payment link always asks.

The one exception: with `confirmed: true`, a draft (sent with the call, or a ready preparation from the same app) and a
person in `signal.people`, the person already read that exact text in Engram's notification and tapped Send. Sending
exactly that text to exactly that person (by name or number) does not ask again. Any other text, or anyone else, asks.

Each app may start 20 tasks an hour.

`id` is an idempotency key: the same `id` from the same app again (a retry after a lost answer, a second tap) starts
nothing and answers the task already started, with its `taskId` and its state now (`started` while it runs, otherwise
as `agent.status` gives it). This holds for as long as the task is kept (a week). A task that could not start is not
kept, so asking again tries again.

### `agent.status`

Arguments: `taskId`. Answer: `{status, message}` with status `running`, `waiting_for_approval`, `done`, `failed`,
`cancelled` or `unknown`. An app sees only the tasks it started. Finished tasks are kept for a week.

## No circles

While ATOM answers a request from Engram (`ai.generate`, `agent.prepare` and the model call behind it), it does not call
Engram back for the profile or memory, and a preparation starts no other preparation. A task started by `agent.act` is
a real task and may read Engram like any other.

## What goes back to Engram

Each task Engram handed over is written back to Engram when it ends (`memory.session`: what was asked, how it ended,
the start of ATOM's answer, and `workId`, the `agent.act` id it came from), including tasks that failed or were
stopped, so Engram knows how the person's answer ended. A task the person asked for themselves has no `workId`.

## What ATOM asks of Engram

ATOM is also a client of Engram's memory. Every one of these calls is in the background, without an approval screen,
and an Engram that does not offer a call yet (-32601) is asked again only six hours later; ATOM then works exactly as
before, from its own stores. An Engram from before this contract answers an unknown tool with -32602 "Unknown tool";
ATOM reads that as -32601 too, and keeps doing so until every Engram in use has the fix. After -32006 (`busy`) a call
is tried once more after `data.retryAfterMs` (600 ms when Engram does not say; Engram never asks for more than 900000
ms, 15 minutes), if that is at most 3 s while the person waits or 15 s in the background; otherwise it waits for its
next turn.

- **Memory.** ATOM keeps its own sealed MEMORY.md and runs from it, so it works offline and without Engram. Once, on
  the first link, its entries (one per bullet or line: `fact` or `pref`) and Today's reminders (`todo` with `remindAt`)
  go to Engram (`memory.import`, in batches of at most 50). This counts as done only when Engram took every batch;
  nothing on the phone is deleted, now or later. After that, each fact the agent saves goes to Engram too
  (`memory.remember`), and `memory_read` shows what Engram keeps about the person (`memory.profile`), framed as data.
  A small sealed copy of Engram's facts, preferences and to-dos (at most 200 entries) stands in when the profile cannot
  be had; Settings > Memory says the memory is kept in Engram and opens it. The copy follows `memory.changes`
  (`types: fact, pref, todo`), at most every ten minutes. The first call, with no cursor yet, sends `since: 0`:
  - the reply is `{v, items, deleted, cursor, more, reset?}`. Each item replaces ATOM's copy of that id; each id in
    `deleted` is dropped, and one ATOM never held is ignored. An id that comes in both is dropped.
  - a ticked-off to-do is an item with `done: true`: it stays in the copy, and is not shown as a fact.
  - `reset: true` means the cursor could not be used: the whole copy is dropped before the reply is merged.
  - `more: true` asks for the next page at once, with the new cursor, up to ten pages a refresh; the rest waits for the
    next refresh.
  - the cursor is kept sealed with the copy after every page, so it survives restarts.
- **Skills and learned routines stay in ATOM**, which runs them and where the person manages them. Engram keeps a copy
  so a new phone can get them back (`memory.skill.put`, answered `{status, ok, id, keptAt, stale}`): built-in skills by
  name and app version, installed skills with
  SKILL.md and their files (each file at most 64 KB, a skill at most 512 KB, one copy at most 240 KB once encoded;
  files left out are named in `filesLeftOut`), routines with their steps (`origin: learned`). Only what changed since
  Engram's last copy is sent, a few seconds after the change; a skill or routine removed from the phone is sent as
  `deleted: true`, switched off and empty. `stale: true` means Engram already holds a newer copy (from another phone)
  and kept that one; ATOM does not send the same copy again until it changes on the phone. `ok: false` is not a keep
  and is sent again later. Each use is reported (`memory.skill.used`: "loaded" for a skill, "done" or
  "failed" for a routine).
- **Restore.** On a fresh install (no installed skills, no routines) with Engram linked, Settings > Skills offers to
  restore what Engram kept (`memory.skills`). ATOM reads every page (`nextCursor`, passed back as `cursor`, up to 50
  pages) from the full result (`structuredContent`; a big record comes alone, with only a summary in the text). A
  cursor Engram no longer knows (-32602) starts the reading over once, from page 1: a `nextCursor` lasts only as long as
  Engram's process, so a restart of Engram in the middle of a restore makes it stale. Each record has every field:
  `deleted` tombstones, `files`, `filesLeftOut` with `partial`, `version`, `keptAt`, `lastUsedAt` and `uses`
  (`loaded`, `done`, `failed`); a tombstone or an empty body is never restored. A `partial` record comes back with its
  SKILL.md and the files that are there, and the person is told in plain words ("Restored without some large files:
  ..."). A partial routine is kept as a guide only: its steps are never run again on their own, in the foreground or
  in the background; the model checks each step on the screen, and the next run that works saves whole steps in its
  place. Skills go through the same checked install as a zip (a valid SKILL.md
  whose name matches, safe paths, the same size limits) and never replace a skill already on the phone; routines are
  read back and checked before they are kept.

## Errors

The contract's codes: -32002 `not_allowed`, -32003 `approval_required` (with `approveAction`), -32004 `too_large`,
-32006 `busy` (also past an hourly limit; `data.retryAfterMs` says when to try again: 5 s when ATOM is answering
another request, the time until the oldest counted request leaves the hour past a limit), -32010 `not_available`, -32011 `cloud_refused`, -32012 `timeout`,
-32013 `user_disabled`, -32602 `invalid_params` (a missing or malformed argument), -32601 `method_not_found` for an unknown method or tool.
