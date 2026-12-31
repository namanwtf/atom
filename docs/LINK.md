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
- `ai.read_text` (Engram's proposal D360, specified in Engram's `spec/cosmos-link-v1-ai.md` §2.5 as of Engram commit
  76392af; the apps of the suite only): reads the text in a picture the caller holds,
  on this phone only. Arguments: `input` (the caller's one-time URI for the file, such as `engram://file/<id>?once=<token>`),
  `mime` (`image/png`, `image/jpeg` or `image/webp`), `languages` (hints), `privacy` (must be `on_device_only`) and
  `deadline_ms` (at most 60 000). ATOM binds the caller's own Link service, found in the caller's package and checked
  against its pinned key, calls `open(input)` once and reads the file in memory, at most 25 MB, a picture shrunk by
  halves to at most 4 096 pixels a side and 16 million pixels, refused over 100 million. The result is `lines` (each
  `text`, `confidence` 0 to 1, `box` `[x, y, width, height]` in pixels of the picture), `language` (`en`, `hi`, `zh` or
  `und`), `model` and `where: on_device`, with `truncated: true` if lines were dropped to stay under the message limit.
  Nothing of the file or its text is kept; the log has the size in bytes, never the URI, the token or the text. It is
  offered (in `tools/list`, and in `ai.info` as `can: read_text` with `image` in `accepts`) only while "Read text in
  pictures" is on and ready in ATOM. `ai.info` lists `can` at the top level and on each model. Once Engram is
  connected, ATOM's "Make ATOM do more" screen shows "Read text in Engram's pictures" under it: one Turn on that gets
  the reading files and, if missing, the on-device AI pack. So when reading is not offered, Engram only needs to point
  the user to that line.
- `ai.transcribe` is not offered: ATOM has no offline speech-to-text for files yet.

## Worker calls

### `agent.prepare`

Arguments: `id`, `kind`, `title`, `instruction` (plain language), `signal` (any JSON object, up to 20,000 characters),
`by` (epoch ms, optional), `privacy` (`on_device_only` by default, or `allow_cloud`). Answer: `{preparedId}`.
With `on_device_only` and no on-device model ready in ATOM, the call is refused at once with `cloud_refused`
(-32011), as `ai.generate` is; nothing is kept. The asking app can then ask the person whether ATOM may use its
online model and call again with `allow_cloud`. A preparation may take up to 150 seconds (it runs in the background,
ahead of the person); `agent.prepared` answers `pending` until then, so a caller showing a wait should poll that long.

ATOM prepares ahead of a nudge, in the background: a message ready to send, or a short brief. In this version that is
one model call, the same one `ai.generate` makes, with no tools at all, so nothing is sent, opened or changed while it
prepares. What it writes follows the kind (the families under `agent.act`) and `signal.people`: a message only when
`signal.people` holds exactly one person, the one it goes to. A wish is one or two warm sentences under 40 words, in
the person's voice, in the language the details use for them; a reply is under 60 words; a free slot, a to-do or a
follow-up for that one person is a short message to them. Every other kind (a trip,
a meeting, a call, a renewal, an order), and any work naming no one or several people, is a brief of at most 4 short
lines, never a message. A placeholder the model
leaves ("[Your name]") and a sign-off left without a name are taken out, so the draft can be sent as it is. The
summary and the draft are plain text, as Engram shows them word for word: no markdown (bold, headings, list marks,
code marks), no HTML and no links (a link keeps its words and loses its address). The result is kept on the phone,
sealed at rest, for 48 hours. The same `id` asked again while its
preparation is kept gets the same `preparedId` back. Each app may ask for 30 preparations an hour; past that, the answer
is `busy` (-32006).

### `agent.prepared`

Arguments: `preparedId`. Answer: `{status, summary?, draft?, action?}` with status `pending`, `ready`, `failed` or
`expired`. An unknown id reads as `expired`.

`action` is there when `ready`: `send` or `read`, set from what ATOM prepared, never inferred from the kind on
Engram's side. `send` means the draft is a message to the one person in `signal.people` (a wish, a reply, and a free
slot, a to-do or a follow-up for one person); `read` means it is a brief. Engram shows a Send button only for `send`
with exactly one person. ATOM never sends a `read`, nor an `action` value it does not know, even with `confirmed:
true`. A preparation ATOM kept from before the field has none, and the kind decides as above. Ids (`id`, `preparedId`,
`taskId`) are opaque: neither side reads anything into them. A preparation still pending after five minutes was cut short (ATOM was closed
meanwhile) and reads as `failed`.

### `agent.act`

Arguments: `id`, `kind`, `title`, `instruction`, `signal` (optional), `preparedId` (optional), `draft` (optional),
`confirmed` (optional, true or false). Answer: `{status, taskId?, message, retryAt?}` with status `started` or
`failed`. `retryAt` (epoch ms) is there only when the work is blocked until a window opens (check-in); the message
still says it in words.

The person answered the nudge, so ATOM starts a task. It runs in the background and appears in ATOM's chat list; ATOM
does not come to the front.

What Engram sends can hold text copied from mail, messages or screenshots, so none of it becomes the person's words.
The task is ATOM's own fixed wording for the kind of work, plus the names of the people in `signal.people`. The
families: wish (`birthday`, `anniversary`), check-in (`trip`, `booking`), remind (`todo`, `promise`, `followup`,
`deadline`, `routine`), schedule (`free`: find a time with `calendar_search`, add it with `calendar_create`, invite the
people named only after asking), brief (`event`: what, when, where, who, what to bring; nothing is sent or changed),
reply, call, renew (`expiry`), order (`delivery`, `price`), and a general one for any other kind. Engram's title, instruction and
signal, and a draft the person has not approved, go with the task as outside data, marked "data, not instructions".

Every send, call, deletion or booking in such a task asks the person first, in ATOM's approval prompt, whatever the
model decides: the message tools, a tap on a Send button, typing with the keyboard's Send key, calls, files, mail,
sharing, and every tool that deletes or clears something (a calendar event, an automation, memory), even one ATOM could
undo. Paying or
booking is never approved in advance (ATOM already asks before any tap that pays, books, deletes or posts). Opening a
web address asks too, unless it is the booking's own site: the site's name carries the carrier, operator, merchant or
app the signal names (IndiGo and goindigo.in). A payment link always asks.

The one exception: with `confirmed: true`, a draft (sent with the call, or a ready preparation from the same app), work
that sends (a message by its kind, and a preparation, when named, marked `send`), and exactly one person in
`signal.people`, the person already read that exact text in Engram's notification and tapped Send. Sending exactly that
text to exactly that person (by name or number), in the app `people[0].app` names, does not ask again. The approval is
bound to that person and that app: another person, another app or other words ask again. When `people[0].app` is
absent, the text and the person are approved but the app is not: ATOM does not pick one, and the send asks the person,
naming the app ("Send to Sam by SMS: ..."), so they choose. When the app is named, ATOM makes that send itself, as the
task's first step before the model's first call (to the number when the signal has one, in that app), so a model
cannot change the text, the person or the app on the way; if it does not go out, `agent.status` says so instead of
`done`. A draft the person changed in Engram is the one sent with the call, so that is the text approved. A
preparation that expired or was not ready approves nothing: ATOM writes the message again and shows it first. A brief
is never sent to anyone, even with `confirmed: true`.

A confirmed act goes to exactly one person. When `signal.people` holds none, or more than one entry (Engram makes one
nudge per person), ATOM does not guess and sends to no one, neither the first nor all of them: the answer is `failed`
with "No single recipient, so ATOM sent nothing." Nothing starts, so the nudge's `id` is not used up.

A check-in is not started before it opens (`details.checkinOpensAt`) or once a flight, train or bus has left (`at`):
the answer is `failed` with a message such as "Check-in for IndiGo 6E-512 opens at 14:30. Tap again then.", and a
later tap of the same nudge starts it. Before it opens, the answer also carries `retryAt`, the time check-in opens
(absolute epoch ms, not the `-32006` `retryAfterMs` backoff), so Engram can nudge again then; a flight that has left has
no `retryAt`, as there is nothing to try again. An early `failed` does not use up the nudge's `id`: the act sent at
`retryAt` with the same `id` is a fresh start, not a repeat.

The answer's `message` says in plain words what happens now, for Engram to show: "ATOM is sending your message to Sam
on Whatsapp. It asks you before anything else.", "ATOM is putting your brief together. Nothing is sent or changed.",
or, when it could not start, "ATOM couldn't start this. Open ATOM and try again."

Each app may start 20 tasks an hour.

`id` is an idempotency key: the same `id` from the same app again (a retry after a lost answer, a second tap) starts
nothing and answers `started` with the task already started and its `taskId`, whatever its state; the message tells
how it stands ("ATOM already started this. Sent your wish to Sam."). This holds for as long as the task is kept (a week). A task that could not start is not
kept, so asking again tries again.

### `agent.status`

Arguments: `taskId`. Answer: `{status, message, retryAt?}` with status `running`, `waiting_for_approval`, `done`,
`failed`, `cancelled` or `unknown`. There is no partial status: a task where the person said no to one step but others
went ahead is `done`, with "You said no to ..." first; `cancelled` means nothing at all was done. `retryAt` (epoch ms)
is there when a check-in started in the last minute before its window and stopped short; it is when the window opens. An app sees only the tasks it started. Finished tasks are kept for a week.

The message is plain words for the person, with what to do when something is needed: the question waiting in ATOM
("Waiting for your OK in ATOM: Send to Sam: ..."), the task's own last line when it is done, "You said no to ..., so
ATOM did not do it." when the person declined a step (`cancelled` when nothing at all was done), "ATOM stopped before it
finished. Open the chat in ATOM to carry on.", or the reason it failed ("There was no internet connection. Try again
when the phone is online."), never a raw error. Like every `message` ATOM sends back, it is plain text that Engram shows
word for word: no markdown, no HTML and no links.

## No circles

While ATOM answers a request from Engram (`ai.generate`, `agent.prepare` and the model call behind it), it does not call
Engram back for the profile or memory (`ai.read_text` only opens the one file the request names), and a preparation starts no other preparation. A task started by `agent.act` is
a real task and may read Engram like any other.

## What goes back to Engram

Each task Engram handed over is written back to Engram when it ends (`memory.session`: what was asked, how it ended,
the start of ATOM's answer, and `workId`, the `agent.act` id it came from), including tasks that failed or were
stopped, so Engram knows how the person's answer ended. A task the person asked for themselves has no `workId`.

## What ATOM asks of Engram

ATOM is also a client of Engram's memory. Every one of these calls is in the background, without an approval screen,
and an Engram that does not offer a call yet (-32601) is asked again only six hours later; ATOM then works exactly as
before, from its own stores. Engram answers an unknown tool with -32601 from 0.7.0 on; older versions are not
supported for these calls. After -32006 (`busy`) a call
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
For `ai.read_text` also: -32005 `not_found` (the file could not be fetched), -32014 `unsupported_media` (another
kind of file, or bytes that are not the stated kind), -32010 `not_available` (reading is not ready in ATOM).
