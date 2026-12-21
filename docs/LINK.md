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

### `agent.status`

Arguments: `taskId`. Answer: `{status, message}` with status `running`, `waiting_for_approval`, `done`, `failed`,
`cancelled` or `unknown`. An app sees only the tasks it started. Finished tasks are kept for a week.

## No circles

While ATOM answers a request from Engram (`ai.generate`, `agent.prepare` and the model call behind it), it does not call
Engram back for the profile or memory, and a preparation starts no other preparation. A task started by `agent.act` is
a real task and may read Engram like any other.

## What goes back to Engram

Each task Engram handed over is written back to Engram when it ends (`memory.session`: what was asked, how it ended,
the start of ATOM's answer), including tasks that failed or were stopped, so Engram knows how the person's answer
ended.

## Errors

The contract's codes: -32002 `not_allowed`, -32003 `approval_required` (with `approveAction`), -32004 `too_large`,
-32006 `busy` (also past an hourly limit), -32010 `not_available`, -32011 `cloud_refused`, -32012 `timeout`,
-32013 `user_disabled`, -32602 `invalid_params` (a missing or malformed argument), -32601 for an unknown method.
