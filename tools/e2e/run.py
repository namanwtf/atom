#!/usr/bin/env python3
"""End-to-end task tests: real agent runs on a CI emulator against a model served on the runner itself.

Runs only on GitHub's disposable runners (see .github/workflows/e2e.yml and docs/TESTING.md). No API key or secret is
involved: the app talks to a llama.cpp server on the runner, which the emulator reaches as 10.0.2.2.

The app is driven through its debug-only hook (app/src/debug, atom.app.e2e.E2eProvider):
  content call --uri content://<pkg>.e2e --method <configure|clear|stop|approve|deny|linux_install>
  content read --uri content://<pkg>.e2e/state        JSON: runs, tool calls, answers, scheduled tasks
Prompts go in through the debug build's EXTRA_RUN_PROMPT, started like a voice command. (Release builds have no such
extra: a prompt another app sends with atom.app.EXTRA_PROMPT only fills the composer.)

Scenarios assert on tool calls and device state, never on exact model wording. Every scenario ends with a screenshot
printed into the log (tools/screenshots/extract.py turns a log back into images) and a crash-buffer check.

Usage: python3 tools/e2e/run.py [scenario ...]     (default: all; E2E_ONLY="a,c" works too)
"""

import datetime
import json
import os
import math
import re
import shlex
import subprocess
import sys
import threading
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "screenshots"))
os.environ.setdefault("SHOT_DIR", "e2e-shots")

import capture  # noqa: E402  (shared adb, UI dump and screenshot helpers)
from capture import PKG, ACTIVITY, adb, sh, find, tap, tap_bounds, shot, launch, bubble_bounds, switch_checked  # noqa: E402

AUTHORITY = f"content://{PKG}.e2e"
SERVER = os.environ.get("E2E_SERVER", "http://127.0.0.1:8080")
# What the app uses: the emulator's alias for the runner's loopback.
APP_BASE_URL = os.environ.get("E2E_APP_BASE_URL", "http://10.0.2.2:8080/v1")
# The real-app benchmark (bench.yml) runs against a real model service instead of the runner's small model: its
# OpenAI-compatible base URL, model name, context window and key come from the workflow, the key from a secret.
REAL_MODEL_URL = os.environ.get("E2E_MODEL_BASE_URL", "").strip()
REAL_MODEL = os.environ.get("E2E_MODEL", "").strip()
REAL_MODEL_KEY = os.environ.get("E2E_MODEL_KEY", "").strip()
REAL_MODEL_CONTEXT = int(os.environ.get("E2E_MODEL_CONTEXT", "") or 1000000)
# Whether the real service reads images (marked screenshots); DeepSeek's chat models read text only.
REAL_MODEL_VISION = os.environ.get("E2E_MODEL_VISION", "1").strip() != "0"
if REAL_MODEL_URL:
    APP_BASE_URL = REAL_MODEL_URL
# Each poll makes the app serialize its runs; on an emulator that translates the app from ARM, keep it light.
POLL_S = 5
# Set by setup() when the device clock can be fixed (adb root); toybox `date` format MMDDhhmmCCYY.ss.
FIXED_TIME = None


def log(msg):
    print(f"[e2e {time.strftime('%H:%M:%S')}] {msg}")
    sys.stdout.flush()


# ------------------------------------------------------------------ model server


def http_json(path, timeout=10):
    with urllib.request.urlopen(SERVER + path, timeout=timeout) as r:
        return json.loads(r.read().decode())


def server_info():
    """Model id (as /v1/models names it) and the real per-slot context window (from /props)."""
    if REAL_MODEL_URL:
        return REAL_MODEL, REAL_MODEL_CONTEXT, {}
    models = http_json("/v1/models")
    model_id = models["data"][0]["id"]
    props = http_json("/props")
    n_ctx = props.get("default_generation_settings", {}).get("n_ctx") or props.get("n_ctx")
    return model_id, int(n_ctx), props


def server_metrics():
    """Cumulative prompt/generation token counts and seconds from llama-server --metrics (None if unavailable)."""
    try:
        with urllib.request.urlopen(SERVER + "/metrics", timeout=5) as r:
            text = r.read().decode()
    except Exception:
        return None
    out = {}
    for name in ("prompt_tokens_total", "prompt_seconds_total", "tokens_predicted_total", "tokens_predicted_seconds_total"):
        m = re.search(r"^llamacpp:" + name + r"\s+([0-9.eE+-]+)", text, re.M)
        out[name] = float(m.group(1)) if m else 0.0
    return out


def speed(before, after):
    if not before or not after:
        return ""
    pt = after["prompt_tokens_total"] - before["prompt_tokens_total"]
    ps = after["prompt_seconds_total"] - before["prompt_seconds_total"]
    gt = after["tokens_predicted_total"] - before["tokens_predicted_total"]
    gs = after["tokens_predicted_seconds_total"] - before["tokens_predicted_seconds_total"]
    parts = []
    if pt:
        parts.append(f"prefill {int(pt)} tok" + (f" @ {pt / ps:.0f} tok/s" if ps else ""))
    if gt:
        parts.append(f"gen {int(gt)} tok" + (f" @ {gt / gs:.1f} tok/s" if gs else ""))
    return ", ".join(parts)


# ------------------------------------------------------------------ app hook


def call(method, arg=None, _timeout=90, **extras):
    cmd = f"content call --uri {AUTHORITY} --method {shlex.quote(method)}"
    if arg is not None:
        cmd += f" --arg {shlex.quote(str(arg))}"
    for k, v in extras.items():
        t = "b" if isinstance(v, bool) else "i" if isinstance(v, int) else "s"
        val = str(v).lower() if isinstance(v, bool) else str(v)
        cmd += f" --extra {shlex.quote(f'{k}:{t}:{val}')}"
    out = sh(cmd, timeout=_timeout).strip()
    m = re.search(r"result=([^,}]*)", out)
    return m.group(1) if m else out


def state():
    for attempt in range(5):
        try:
            raw = adb("exec-out", "content", "read", "--uri", f"{AUTHORITY}/state", timeout=60)
            return json.loads(raw.decode(errors="replace"))
        except Exception as e:  # app restarting after a crash, binder busy...
            if attempt == 4:
                log(f"state unreadable: {e}")
            time.sleep(2)
    check_device()
    return {"runs": [], "scheduledTasks": [], "unreadable": True}


class DeviceGone(Exception):
    """The emulator itself stopped answering: nothing after this can be measured."""


def check_device():
    try:
        r = subprocess.run(["adb", "get-state"], capture_output=True, timeout=20)
        if r.stdout.decode(errors="replace").strip() == "device":
            return
        detail = (r.stdout + r.stderr).decode(errors="replace").strip()
    except subprocess.TimeoutExpired:
        detail = "adb get-state timed out"
    raise DeviceGone(f"the emulator stopped answering ({detail})")


def run_ids():
    return {r["runId"] for r in state().get("runs", [])}


def send_prompt(prompt):
    out = sh(f"am start -n {ACTIVITY} -a android.intent.action.MAIN --es atom.app.debug.EXTRA_RUN_PROMPT {shlex.quote(prompt)}")
    if "Error" in out:
        log(f"prompt intent failed: {out.strip()[:300]}")


def clear_crashes():
    adb("logcat", "-b", "crash", "-c")


def crash_log():
    """The whole crash buffer since the last clear, one line per entry (empty string when clean)."""
    text = adb("logcat", "-d", "-b", "crash", timeout=60).decode(errors="replace")
    return "\n".join(ln for ln in text.splitlines() if ln.strip() and not ln.startswith("--------- beginning"))


_FATAL_SIGNAL = re.compile(r"Fatal signal \d+ .*\bpid (\d+) \(([^)]*)\)")
_TOMBSTONE_PID = re.compile(r"\bpid: (\d+), tid: \d+, name: .*>>> (.+?) <<<")
_JAVA_PROCESS = re.compile(r"\bProcess: ([^,\s]+), PID: (\d+)")
_UPTIME = re.compile(r"Process uptime: (\d+)s")
_CMDLINE = re.compile(r"Cmdline: (.*)")


def crash_entries(text):
    """Splits the crash buffer into one entry per crash: a Java crash (FATAL EXCEPTION) or a native tombstone
    (Fatal signal, then tombstoned's DEBUG lines). Each entry: kind, process, cmdline, uptime (s, natives only), lines."""
    entries = []
    cur = None
    for ln in text.splitlines():
        starts_java = "FATAL EXCEPTION" in ln
        signal = _FATAL_SIGNAL.search(ln)
        header = " DEBUG " in ln and "*** *** ***" in ln
        # tombstoned's header continues the Fatal signal line it belongs to.
        if header and cur is not None and cur["kind"] == "native" and not cur["debug"]:
            cur["debug"] = True
        elif starts_java or signal or header:
            cur = {"kind": "java" if starts_java else "native", "process": "", "cmdline": "", "uptime": None,
                   "debug": header, "lines": []}
            if signal:
                cur["process"] = signal.group(2)
            entries.append(cur)
        if cur is None:
            cur = {"kind": "other", "process": "", "cmdline": "", "uptime": None, "debug": False, "lines": []}
            entries.append(cur)
        cur["lines"].append(ln)
        m = _JAVA_PROCESS.search(ln) or _TOMBSTONE_PID.search(ln)
        if m:
            cur["process"] = m.group(1) if m.re is _JAVA_PROCESS else m.group(2).strip()
        m = _UPTIME.search(ln)
        if m:
            cur["uptime"] = int(m.group(1))
        m = _CMDLINE.search(ln)
        if m and not cur["cmdline"]:
            cur["cmdline"] = m.group(1).strip()
    return entries


def attribute_crashes(text, elapsed_s):
    """Splits crash entries into (scenario's, background). The scenario's: any crash of ATOM's own process, and any
    crash of a process ATOM started (its path or package in the entry) that began during this scenario. Background:
    processes ATOM started before this scenario (by its tombstone's uptime, e.g. the Linux install the setup
    queued) and crashes of other processes. Background crashes are printed and listed, never dropped."""
    mine, background = [], []
    for e in crash_entries(text):
        proc = e["process"]
        own = proc == PKG or proc.startswith(PKG + ":")
        started_by_app = any(PKG in ln for ln in e["lines"])
        older = e["uptime"] is not None and e["uptime"] > elapsed_s + 5
        if own or (started_by_app and not older):
            mine.append(e)
        else:
            background.append(e)
    return mine, background


BACKGROUND_CRASHES = []


def report_background(key, entries, when):
    """Prints crashes not caused by the scenario under their own heading and keeps them for the summary."""
    for e in entries:
        what = f"{e['process'] or 'unknown process'}" + (f" ({e['cmdline'][:160]})" if e["cmdline"] else "")
        age = f", running {e['uptime']}s" if e["uptime"] is not None else ""
        BACKGROUND_CRASHES.append(f"{key} ({when}): {e['kind']} crash of {what}{age}")
        print(f"=====BACKGROUND CRASH {key}=====")
        print(f"process: {e['process'] or '-'}; cmdline: {e['cmdline'] or '-'}; uptime: {e['uptime'] if e['uptime'] is not None else '-'}s; seen {when}")
        print("\n".join(e["lines"][:80]))
        print("=====END=====")


def app_alive():
    return bool(sh(f"pidof {PKG}").strip())


def names(run):
    return [c["name"] for c in run.get("toolCalls", [])]


# ATOM's own summary of a run that ended without the model's answer (RunSummary in the app): a head line about the
# steps, then a list. It is no answer from the model, so the scenarios' answer checks do not count it.
SUMMARY = re.compile(r"^(Stopped|The run failed|The model ran out of room|Finished) .*\b\d+ steps?\b.*\n\n- ")


def run_summary(run):
    text = (run.get("finalText") or "").strip()
    return text if SUMMARY.match(text) else ""


def answer(run):
    text = (run.get("finalText") or "").strip()
    return "" if SUMMARY.match(text) else text


class Pace:
    """How much slower than usual this machine runs the model, from the speed each scenario measured. The same runner
    type can be three times slower from one job to the next; a fixed time limit then fails scenarios for the machine's
    sake. Both speeds count: reading the prompt (prefill) and writing the reply (generation), whichever is further
    below usual. Model waits are multiplied by [factor] (1 on a usual machine, at most [MAX]; never below the written
    limit); device waits are not. A longer wait never runs past [hard_end], so the job ends inside its own limit."""

    REF = 20.0  # prompt tokens per second a usual CI machine reaches during scenarios
    REF_GEN = 3.0  # generated tokens per second on a usual CI machine
    MAX = 2.5
    MIN_TOKENS = 300  # a scenario that read fewer prompt tokens says little about the speed
    MIN_GEN_TOKENS = 20  # nor one that wrote fewer tokens

    def __init__(self):
        self.samples = []
        self.gen_samples = []
        self.factor = 1.0
        self.hard_end = None  # time.time() after which no wait is lengthened
        self.logged = None

    @staticmethod
    def _rate(before, after, tokens_key, seconds_key, least):
        tokens = after[tokens_key] - before[tokens_key]
        seconds = after[seconds_key] - before[seconds_key]
        return tokens / seconds if tokens >= least and seconds > 0 else None

    def observe(self, before, after):
        if not before or not after:
            return
        prompt = self._rate(before, after, "prompt_tokens_total", "prompt_seconds_total", self.MIN_TOKENS)
        gen = self._rate(before, after, "tokens_predicted_total", "tokens_predicted_seconds_total", self.MIN_GEN_TOKENS)
        if prompt:
            self.samples.append(prompt)
        if gen:
            self.gen_samples.append(gen)
        # The slowest of the last three: one quick reading (the warm-up reads a long cached prompt fast) must not
        # take back the time a slow machine needs.
        need = [1.0]
        if self.samples:
            need.append(self.REF / min(self.samples[-3:]))
        if self.gen_samples:
            need.append(self.REF_GEN / min(self.gen_samples[-3:]))
        self.factor = min(self.MAX, max(need))
        if self.logged is None or abs(self.factor - self.logged) >= 0.1:
            self.logged = self.factor
            p = f"{min(self.samples[-3:]):.0f}" if self.samples else "?"
            g = f"{min(self.gen_samples[-3:]):.1f}" if self.gen_samples else "?"
            log(f"machine speed: prefill {p} tok/s (usual {self.REF:.0f}), gen {g} tok/s (usual {self.REF_GEN:.0f}); "
                f"model time limits x{self.factor:.1f}")

    def scale(self, seconds):
        longer = int(seconds * self.factor)
        if self.hard_end is not None and longer > seconds:
            longer = min(longer, max(seconds, int(self.hard_end - time.time())))
        return longer


PACE = Pace()


class Watch:
    """Polls the app state for the newest run that was not there before, approving any confirmation on the way."""

    def __init__(self, known, source=None, approve=True):
        self.known = set(known)
        self.source = source
        self.approve = approve
        # Every approval prompt the run showed, with the tool that asked.
        self.approvals = []
        self.approval_ids = set()
        self.run = None
        self.seen_calls = 0
        self.mid_shot = False
        # When the step now running first showed no result, and whether ATOM's threads were dumped for a stuck step.
        self.step_since = None
        self.stacks_dumped = False

    def stuck_stacks(self, tool):
        """Once per run: ATOM's Java stacks while a step hangs (debuggerd -j; needs adb root), the main thread and any
        thread in ATOM's own code, so a 60 s step timeout shows where it was stuck."""
        self.stacks_dumped = True
        out = sh(f"debuggerd -j $(pidof {PKG}) 2>&1", timeout=60)
        blocks = [b for b in re.split(r"\n\s*\n", out) if '"main"' in b or "atom." in b]
        print(f"=====STUCK STACKS ({tool}, {len(blocks)} threads)=====")
        print("\n\n".join(blocks)[:30000] or out[:3000])
        print("=====END=====")
        sys.stdout.flush()

    def poll(self):
        s = state()
        runs = [r for r in s.get("runs", []) if r["runId"] not in self.known and (self.source is None or r["source"] == self.source)]
        if not runs:
            return None
        run = max(runs, key=lambda r: r["startedAt"])
        self.run = run
        calls = run.get("toolCalls", [])
        # Each call is logged once its result is in (or the run ended without one).
        while self.seen_calls < len(calls):
            c = calls[self.seen_calls]
            if c.get("result") is None and run["active"]:
                key = (self.seen_calls, c["name"])
                if self.step_since is None or self.step_since[0] != key:
                    self.step_since = (key, time.time())
                elif not self.stacks_dumped and time.time() - self.step_since[1] > 40:
                    self.stuck_stacks(c["name"])
                break
            res = (c.get("result") or "(no result)").replace("\n", " ")[:200]
            log(f"  tool {c['name']} {c.get('args', '')[:160]} -> {'ERROR ' if c.get('isError') else ''}{res}")
            self.seen_calls += 1
        pending = run.get("pending")
        if pending and pending["id"] not in self.approval_ids:
            self.approval_ids.add(pending["id"])
            self.approvals.append(dict(pending, tool=run.get("currentTool")))
        if pending and self.approve:
            log(f"  approving ({run.get('currentTool')}, allow-all offered: {pending.get('taskGrantable')}): {pending['action'][:200]}")
            call("approve", pending["id"])
        return run

    def wait(self, timeout, name, until=None):
        """Waits until the run ends (or [until] says so). Returns the last run state, or None if none started. The limit
        grows on a machine slower than usual ([PACE])."""
        if PACE.factor > 1:
            log(f"  time limit {timeout}s x{PACE.factor:.1f} for this machine's speed = {PACE.scale(timeout)}s")
        timeout = PACE.scale(timeout)
        start = time.time()
        last_phase = None
        while time.time() - start < timeout:
            run = self.poll()
            if run:
                phase = run["phase"] + (f" ({run['currentTool']})" if run.get("currentTool") else "")
                if phase != last_phase:
                    log(f"  phase {phase}, tokens in/out {run.get('inputTokens')}/{run.get('outputTokens')}")
                    last_phase = phase
                if until and until(run):
                    return run
                if not run["active"]:
                    return run
            if not self.mid_shot and time.time() - start > 150:
                self.mid_shot = True
                # A picture only: a UI dump (uiautomator) would switch ATOM's accessibility service off mid-task.
                capture.shot_only(f"{name}_mid")
            time.sleep(POLL_S)
        log(f"  timed out after {timeout}s")
        if self.run and self.run["active"] and until is None:
            # Free the single model slot for the next scenario: an abandoned run would keep the server busy.
            log("  stopping the run: " + call("stop", self.run["conversationId"]))
            end = time.time() + 60
            while time.time() < end:
                run = self.poll()
                if run and not run["active"]:
                    break
                time.sleep(POLL_S)
            self.run["timedOut"] = True
        return self.run


# ------------------------------------------------------------------ scenarios


class Result:
    def __init__(self, key, title, core=True):
        self.key, self.title, self.core = key, title, core
        self.passed = False
        self.notes = []
        self.tools = []
        self.duration = 0.0
        self.speed = ""
        self.skipped = None

    def skip(self, reason):
        """Not run here, for a reason found at run time on this device (printed, listed, never counted as passed)."""
        self.skipped = reason
        self.notes.append("skipped: " + reason)

    @property
    def verdict(self):
        if self.skipped:
            return "SKIPPED"
        return "PASS" if self.passed else ("FAIL" if self.core else "FAIL (optional)")

    def check(self, ok, what):
        self.notes.append(("ok: " if ok else "FAIL: ") + what)
        return ok


A11Y = f"{PKG}/atom.device.AtomAccessibilityService"


def ensure_accessibility(wait_s=30):
    """Atom's accessibility service, as a user enables it in Settings. It does not always connect on the first
    try on a fresh emulator, so it is switched off and on again until the app reports it connected."""
    for attempt in range(3):
        end = time.time() + wait_s
        while time.time() < end:
            if state().get("accessibility"):
                return True
            time.sleep(3)
        log(f"accessibility service not connected; enabling it again (attempt {attempt + 1})")
        sh("settings put secure enabled_accessibility_services ''")
        time.sleep(2)
        sh(f"settings put secure enabled_accessibility_services {A11Y}")
        sh("settings put secure accessibility_enabled 1")
    log("accessibility service still not connected; screen tools will fail")
    return False


def freeze_clock():
    """Sets the device clock to the same minute (09:00 today) before every run, so each task sees the same time:
    the user turn that carries the time is then the same from run to run, and the server's prompt cache matches
    across re-runs of a scenario."""
    if FIXED_TIME:
        sh(f"date {FIXED_TIME} >/dev/null")


def real_clock():
    """Sets the device clock back to the real time (UTC, as the device runs) for a download from the internet. A
    secure server staples a fresh proof that its certificate is still good; issued after 09:00 today, that proof is
    from the future for a phone frozen at 09:00, and Android refuses the connection ("Chain validation failed").
    Call freeze_clock() after the download."""
    if FIXED_TIME:
        sh(f"date {time.strftime('%m%d%H%M%Y.%S', time.gmtime())} >/dev/null")


def post_notification(args):
    """`cmd notification post` as the shell user: adb may be root here, and a notification needs a package behind it."""
    post = f"cmd notification post {args}"
    out = sh(f"su 2000 {post}" if FIXED_TIME else post)
    if out.strip():
        log(f"  notification post: {out.strip()[:200]}")


def agent_task(res, prompt, timeout, source=None, background=False, must_finish=True, accessibility=True):
    # The harness's own UI dumps (uiautomator) hold ATOM's accessibility service off while they run, and a crashed
    # dump can leave it off: a task that needs the screen then fails for the harness's sake, not the app's. Unless
    # the scenario turned the service off on purpose, it is switched back on before the task starts.
    if accessibility and not state().get("accessibility"):
        log("  accessibility service not connected before the task; enabling it again")
        res.notes.append("harness: accessibility was off before the task and was switched on again")
        ensure_accessibility(wait_s=10)
    known = run_ids()
    w = Watch(known, source=source)
    freeze_clock()
    send_prompt(prompt)
    if background:
        # The chat keeps running in the task service; off screen the emulator stops drawing and leaves the CPU
        # to the model server.
        time.sleep(5)
        sh("input keyevent KEYCODE_HOME")
    run = w.wait(timeout, res.key)
    if run is None:
        res.check(False, "no run started")
        return None
    run["approvals"] = w.approvals
    res.tools = names(run)
    finished = not run.get("timedOut") and not run["active"]
    what = f"run finished within {PACE.scale(timeout)}s ({run['phase']}, outcome {run.get('outcome')})"
    if must_finish or finished:
        res.check(finished, what)
    else:
        # A small model may keep going after the part being checked; the scenario's own checks still apply.
        res.notes.append("note: not " + what)
    if run.get("error"):
        res.notes.append(f"error: {run['error'][:300]}")
    if run.get("notice"):
        res.notes.append(f"notice: {run['notice'][:200]}")
    log(f"  answer: {answer(run)[:600]!r}")
    if run.get("availableTools"):
        log(f"  tools offered to the model: {len(run['availableTools'])}")
    return run


def s_warm_up(res):
    """Not a test: the first request carries Atom's whole system prompt and every core tool schema, which takes the
    runner's CPU minutes to read. Done once here, with the app in the background; every scenario after it reuses
    the server's cached prompt."""
    run = agent_task(res, "Reply with just the word OK.", 1500, background=True)
    if run is not None:
        res.check(bool(answer(run)), "an answer came back")


def linux_cannot_run_guest(linux):
    """Why this device cannot run Linux guest commands at all, or None. Found at run time, so a runner where PRoot
    works runs scenario a again by itself. On the x86_64 CI emulator the arm64 PRoot runs through ndk_translation
    and runs no guest command (#62)."""
    if "Ready" in linux:
        probe = call("run_tool", json.dumps({"name": "terminal_run", "args": {"command": "echo e2e-probe-ok", "env": "linux", "timeout_s": 60}}))
        log(f"  Linux probe: {probe[:200]}")
        if "e2e-probe-ok" not in probe and "timed out" in probe:
            return f"PRoot ran no guest command in 60 s (probe `echo e2e-probe-ok`: {probe[:160]})"
        return None
    if "Installing" not in linux:
        return None
    queued = SETUP.get("linux_queued_at")
    waited = time.time() - queued if queued else 0
    # The installer's latest output line rides along with its progress; none at all after 10 minutes means its
    # first guest command never printed (apk update prints at once).
    if "detail=null" in linux and waited >= 600:
        return f"PRoot ran no guest command: the Linux installer printed nothing in {waited / 60:.0f} min ({linux[:200]})"
    # The same seen from the processes: PRoot waits for its guest while the guest sits stopped under ptrace with no
    # CPU time at all, 60 s apart (it never ran an instruction of the guest's command).
    first = proot_tracees()
    if not first:
        return None
    time.sleep(60)
    second = proot_tracees()
    stuck = [p for p in first if p in second and second[p] == first[p] == ("t", "00:00:00")]
    if stuck and len(stuck) == len(second):
        return f"PRoot ran no guest command in 60 s: its guest process {', '.join(stuck)} stayed stopped under ptrace with no CPU time"
    return None


def proot_tracees():
    """PRoot's guest processes now: pid -> (state, cpu time). A guest is a libproot.so process whose parent is
    another libproot.so process (the tracer)."""
    rows = {}
    for ln in sh("ps -A -o PID=,PPID=,STAT=,TIME=,ARGS=").splitlines():
        parts = ln.split(None, 4)
        if len(parts) == 5 and "libproot.so" in parts[4]:
            rows[parts[0]] = (parts[1], parts[2][:1], parts[3])
    return {pid: (st, t) for pid, (ppid, st, t) in rows.items() if ppid in rows}


def s_vibe(res):
    """a. Terminal: write and run a script, report its output."""
    st = state()
    deadline = time.time() + 240
    while "Ready" not in st.get("linux", "") and "Failed" not in st.get("linux", "") and time.time() < deadline:
        log(f"  waiting for Linux: {st.get('linux', '')[:400]}")
        time.sleep(15)
        st = state()
    res.notes.append(f"linux: {st.get('linux', '')[:400]}")
    why = linux_cannot_run_guest(st.get("linux", ""))
    if why:
        res.skip(why)
        return
    run = agent_task(res, "In the terminal, create hello.py that prints the sum of 2 and 3, run it, and tell me the output.", 900)
    if run is None:
        return
    terminal = [n for n in names(run) if n.startswith("terminal_") or n in ("shell", "file_write")]
    res.check(bool(terminal), f"terminal/shell tools called: {terminal or 'none'}")
    res.check(re.search(r"\b5\b", answer(run)) is not None, "answer contains 5")
    # The answer alone could be the model's arithmetic; the script must really have printed it.
    ran = [c for c in run.get("toolCalls", []) if c["name"] in terminal and re.search(r"(?m)^\s*5\s*$", c.get("result") or "")]
    res.check(bool(ran), "a terminal result shows the script printing 5")
    check_shell_approvals(res, run.get("approvals", []))


def s_browser(res):
    """b. Built-in agent browser (browser_open), not the external browser (open_url)."""
    run = agent_task(res, "Open the agent browser and summarize the top story on https://example.com.", 600)
    if run is None:
        return
    n = names(run)
    offered = run.get("availableTools") or []
    if offered:
        res.notes.append(f"browser tools offered: {sorted(t for t in offered if t.startswith('browser_')) or 'none'}")
    res.check("browser_open" in n, "browser_open called")
    opened = [c for c in run.get("toolCalls", []) if c["name"] == "browser_open"]
    if opened:
        res.check(any(not c.get("isError") for c in opened), "browser_open loaded the page (no error result)")
    res.check("open_url" not in n, "open_url not called")
    res.check(bool(answer(run)), "non-empty answer")


def s_browser_read(res):
    """o. Agent browser end to end: the page loads in Atom's own browser, its text is read, and the model summarizes it.

    Guards the 4.0.4 failure where every browser_open died with "WebView method was called on thread ...".
    """
    run = agent_task(
        res,
        "Use the agent browser to open https://example.com, read the page, and tell me in one sentence what it says.",
        600,
    )
    if run is None:
        return
    calls = run.get("toolCalls", [])
    browser = [c for c in calls if c["name"].startswith("browser_")]
    res.check(bool(browser), f"browser tools called: {[c['name'] for c in browser] or 'none'}")
    threading = [c for c in browser if "thread" in (c.get("result") or "").lower() and c.get("isError")]
    res.check(not threading, "no WebView threading errors" + (f": {threading[0].get('result', '')[:200]}" if threading else ""))
    opened = [c for c in browser if c["name"] == "browser_open" and not c.get("isError")]
    res.check(bool(opened), "browser_open succeeded")
    read = [c for c in browser if not c.get("isError") and "example domain" in (c.get("result") or "").lower()]
    res.check(bool(read), "the page text (Example Domain) reached the model")
    res.check(re.search(r"example|illustrative|domain", answer(run), re.I) is not None, "the answer summarizes the page")


def s_site(res):
    """p (optional). Make a website: a file is written through the site tools and its live preview loads."""
    run = agent_task(res, "Make a one-page site that says hello.", 900)
    if run is None:
        return
    calls = run.get("toolCalls", [])
    site_calls = [c["name"] for c in calls if c["name"].startswith("site_")]
    res.check(bool(site_calls), f"site tools called: {site_calls or 'none'}")
    wrote = [c for c in calls if c["name"] == "site_write" and not c.get("isError")]
    created = [c for c in calls if c["name"] == "site_create" and not c.get("isError")]
    res.check(bool(wrote or created), "a site file was written")
    # The files themselves, read from the app's private storage (debug builds allow run-as).
    listing = sh(f"run-as {PKG} sh -c 'ls -R files/sites 2>/dev/null'").strip()
    log(f"  files/sites: {listing[:400]!r}")
    pages = sh(f"run-as {PKG} sh -c 'cat files/sites/*/index.html 2>/dev/null'")
    res.check("index.html" in listing, "files/sites/<site>/index.html exists")
    res.check(re.search(r"hello", pages, re.I) is not None, "a page says hello")
    previews = [c for c in calls if c["name"] == "site_preview" and not c.get("isError")]
    res.check(bool(previews), "site_preview succeeded")
    # The site's address: its own origin, answered by Atom's WebViews from the files. Nothing listens on a port, so
    # there is no server to reach from outside the app; the page is checked through the app and the files instead.
    url = None
    for c in previews:
        m = re.search(r"URL: (https://([a-z0-9-]+)-([a-z0-9]{6})\.invalid/)", c.get("result") or "")
        if m:
            url = m
    if url is None:
        res.check(False, "site_preview returned the site's https://<id>-<tag>.invalid/ address")
        return
    site_id, tag = url.group(2), url.group(3)
    log(f"  site address: {url.group(1)}")
    stored_tag = sh(f"run-as {PKG} sh -c 'cat files/sites/{site_id}/.origin 2>/dev/null'").strip()
    res.check(stored_tag == tag, f"the address is site {site_id}'s own origin (stored tag {stored_tag!r})")
    page = sh(f"run-as {PKG} sh -c 'cat files/sites/{site_id}/index.html 2>/dev/null'")
    res.check(re.search(r"hello", page, re.I) is not None, f"files/sites/{site_id}/index.html says hello")
    # Through the app: the preview screen of that site (site_preview opened it in this foreground chat; if it was
    # closed meanwhile, its route opens it again) loads the page from the site's files.
    if not find("^Close preview$"):
        log("  the preview is not on screen; opening its route")
        launch(f"web/sites/preview/{site_id}", wait=6)
    time.sleep(3)
    res.check(find("^Close preview$") is not None, "the preview screen is open")
    res.check(find(re.escape(f"{site_id}-{tag}.invalid")) is not None, "the preview shows the site's own address")
    shown = [t or d for _, t, d, _ in ui_nodes() if (t or d)]
    log(f"  on screen: {shown[:40]!r}")
    res.check(any(re.search(r"hello", x, re.I) for x in shown), "the preview shows the page (it says hello)")
    shot("e2e_p_preview")


def zen_mode():
    return sh("settings get global zen_mode").strip()


def s_dnd(res):
    """c. Phone control: Do Not Disturb on."""
    sh("cmd notification set_dnd off")
    time.sleep(1)
    res.notes.append(f"zen_mode before: {zen_mode()}")
    run = agent_task(res, "Turn on Do Not Disturb.", 480)
    if run is None:
        return
    n = names(run)
    res.check(any(x in n for x in ("set_do_not_disturb", "set_toggle", "set_sound_mode")), "DND tool called")
    z = zen_mode()
    res.check(z not in ("0", "", "null"), f"zen_mode after: {z}")
    sh("cmd notification set_dnd off")


def s_notification(res):
    """d. Context: read the last notification."""
    post_notification("-S bigtext -t 'Dinner' tag1 'Pizza at 8'")
    time.sleep(3)
    # What the shade holds, so a wrong answer can be told from a notification that never posted.
    shade = sh("dumpsys notification --noredact | grep -E 'android\\.(title|text)=' | head -8")
    log(f"  shade: {' | '.join(l.strip() for l in shade.splitlines())[:300]}")
    run = agent_task(res, "What was my last notification about?", 480)
    # Which apps posted what is showing (newest system notices such as "keyboard configured" included), after the run.
    recs = sh("dumpsys notification --noredact | grep -oE 'NotificationRecord\\([^)]*pkg=[^ ]+[^)]*' | head -10")
    log(f"  posted by: {' | '.join(re.sub(r'NotificationRecord[(]0x[0-9a-f]+: ', '', l.strip())[:90] for l in recs.splitlines())[:900]}")
    if run is None:
        return
    n = names(run)
    for c in run.get("toolCalls", []):
        if c.get("name") in ("notifications_current", "notification_history"):
            log(f"  {c['name']} result: {(c.get('result') or '')[:200]!r}")
    res.check(any(x in n for x in ("notifications_current", "notification_history")), "notification tool called")
    res.check(re.search(r"pizza|dinner", answer(run), re.I) is not None, "answer mentions Pizza or Dinner")


def s_schedule(res):
    """e. Scheduling: a daily reminder becomes a scheduled task."""
    before = state().get("scheduledTasks", [])
    run = agent_task(res, "Every day at 9am remind me to drink water.", 480)
    if run is None:
        return
    res.check("scheduled_task_create" in names(run), "scheduled_task_create called")
    tasks = []
    for _ in range(5):  # the automation engine saves asynchronously
        tasks = state().get("scheduledTasks", [])
        if len(tasks) > len(before):
            break
        time.sleep(2)
    new = [t for t in tasks if t.get("id") not in {b.get("id") for b in before}]
    for t in new:
        res.notes.append(f"task: {t.get('name')!r} {str(t.get('schedule'))[:80]}")
    res.check(bool(new), f"scheduled task exists ({len(tasks)} total)")
    # "Every day at 9am": a reminder for once is the wrong result (run 53134241628 made one and the test passed).
    if new:
        res.check(any('daily' in str(t.get("schedule")) for t in new), "the reminder repeats every day")


def tap_notification_stop():
    """The running-task notification's Stop button, from the shade. True when it was found and tapped."""
    sh("cmd statusbar expand-notifications")
    time.sleep(2.5)
    ok = tap("^Stop$|^STOP$", wait=1.5)
    if not ok:
        # A collapsed notification hides its buttons: tap its Expand (the one nearest the task's text), look again.
        nodes = capture.dump()
        task = next((b for t, d, b in nodes if b and re.match(r"Check the device status", t or "")), None)
        expands = [b for t, d, b in nodes if b and (t == "Expand" or d == "Expand")]
        if task and expands:
            cy = (task[1] + task[3]) // 2
            tap_bounds(min(expands, key=lambda b: abs((b[1] + b[3]) // 2 - cy)))
            time.sleep(1.5)
            ok = tap("^Stop$|^STOP$", wait=1.5)
        if not ok:
            shot("f_shade")
    sh("cmd statusbar collapse")
    return ok


def s_stop(res):
    """f. Stop mid-task: after the first tool call, stop; the partial run must be kept."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send_prompt(
        "Check the device status, then list my installed apps, then read the screen, then check the time and location, "
        "and finally write a detailed report about everything you found."
    )
    run = w.wait(480, res.key, until=lambda r: bool(r.get("toolCalls")) or bool(r.get("currentTool")))
    if run is None:
        res.check(False, "no run started")
        return
    if not run["active"]:
        res.tools = names(run)
        res.check(False, f"run ended before the first tool call ({run['phase']})")
        return
    log("  first tool call seen; stopping from the notification")
    how = "notification Stop button" if tap_notification_stop() else None
    if how is None:
        log("  Stop button not found in the shade; sending the same broadcast through the debug hook")
        call("stop", run["conversationId"])
        how = "stop broadcast"
    res.notes.append(f"stopped via {how}")
    run = w.wait(90, res.key)
    res.tools = names(run)
    res.check(not run["active"], f"run ended ({run['phase']})")
    res.check(run["phase"] == "Cancelled" or run.get("outcome") == "Cancelled", "marked stopped (Cancelled)")
    time.sleep(2)
    saved = state()
    again = next((r for r in saved.get("runs", []) if r["runId"] == run["runId"]), run)
    count = again.get("savedMessages") or 0
    res.check(count >= 2, f"partial history saved ({count} messages, notices {again.get('savedNotices')})")
    res.check(app_alive(), "app process alive")


def s_character(res):
    """g. Character library: open Lumen."""
    launch("characters/library", wait=4)
    found = None
    for _ in range(8):  # the library loads its cards after the screen appears
        found = find("^Lumen$") or find(r"^Lumen\b")
        if found:
            break
        time.sleep(2)
    if not res.check(found is not None, "Lumen listed"):
        shot(f"{res.key}_library")
        return
    tap_bounds(found)
    time.sleep(5)
    res.check(app_alive(), "app process alive after opening Lumen")
    shot(f"{res.key}_lumen")
    # Back to the chat, so the next tasks do not start on this screen.
    capture.back()
    capture.back()


def keyboard_shown():
    return "mInputShown=true" in sh("dumpsys input_method | grep mInputShown")


def ui_nodes():
    """The current UI hierarchy as (class, text, desc, bounds) tuples (capture.dump without the class)."""
    import xml.etree.ElementTree as ET

    for _ in range(3):
        sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1")
        try:
            root = ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml"))
            break
        except ET.ParseError:
            time.sleep(1)
    else:
        return []
    out = []
    for n in root.iter("node"):
        b = re.findall(r"\d+", n.get("bounds", ""))
        out.append((n.get("class", ""), n.get("text", ""), n.get("content-desc", ""), tuple(int(x) for x in b) if len(b) == 4 else None))
    return out


def composer_and_send():
    """The mini chat's composer field while it holds the typed text (an EditText; the sent message in the list is
    plain text) and its Send button, from a fresh dump."""
    nodes = ui_nodes()
    field = next((b for c, t, d, b in nodes if b and "EditText" in c and re.search(r"2 plus 2", t or "")), None)
    send = next((b for c, t, d, b in nodes if b and (d == "Send" or t == "Send")), None)
    return field, send


def bubble_send(res):
    """Taps the mini chat's Send. The overlay moves up for the keyboard, and the accessibility bounds of its nodes can
    still be the ones from before the move: a tap there lands on the keyboard's Enter key (scenario h never passed
    for this; a run showed the composer's bounds lagging as well). So the keyboard is closed first (the first Back
    closes only the keyboard; the panel stays), the panel is given a moment to settle, and Send is found again from a
    fresh dump, on the composer field's row (both are bottom-aligned 46 dp). If the message is still in the composer
    after the tap, Send is found and tapped once more. Every tap logs the bounds it used."""
    if keyboard_shown():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(2.5)
        log(f"  keyboard closed before tapping Send (shown now: {keyboard_shown()})")
    for attempt in ("keyboard closed", "again"):
        field, send = composer_and_send()
        ime = keyboard_shown()
        if field is None or send is None:
            log(f"  {attempt}: composer with the typed text {field}, Send {send}, keyboard shown {ime}; cannot send")
            res.notes.append(f"{attempt}: composer {field}, Send {send}")
            return False
        x = (send[0] + send[2]) // 2
        y = (field[1] + field[3]) // 2
        log(f"  tapping Send at ({x},{y}) [{attempt}]: Send node {send}, composer node {field}, keyboard shown {ime}")
        res.notes.append(f"Send tap ({attempt}) at ({x},{y}); Send {send}, composer {field}, keyboard shown {ime}")
        sh(f"input tap {x} {y}")
        time.sleep(2.5)
        field_after, _ = composer_and_send()
        if field_after is None:
            return True
        log(f"  the message is still in the composer after the tap ({field_after})")
    return False


def s_bubble(res):
    """h. Floating bubble: mini chat send, reply in the bubble's conversation."""
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    launch("overlay/settings", wait=3)
    on = switch_checked("Floating bubble")
    if on is False:
        tap("^Floating bubble$", wait=2)
        on = switch_checked("Floating bubble")
    res.notes.append(f"bubble switch: {on}")
    sh("input keyevent KEYCODE_HOME")
    time.sleep(3)
    b = bubble_bounds()
    if not res.check(b is not None, "bubble window shown"):
        return
    tap_bounds(b)
    time.sleep(3)
    send = find("^Send$")
    mic = find("^Dictate$")
    if not res.check(send is not None or mic is not None, "mini chat open"):
        return
    anchor = mic or send
    sh(f"input tap {max(60, anchor[0] - 260)} {(anchor[1] + anchor[3]) // 2}")
    time.sleep(2)
    # One long `input text` can lose its tail on the slow emulator (a run showed "What is 2 plu"), so the text is
    # typed a few characters at a time and typed again if the field does not hold all of it.
    typed = type_steadily("What is 2 plus 2?")
    res.notes.append(f"typed: {typed!r}")
    time.sleep(1)
    shot(f"{res.key}_typed")
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    sent = bubble_send(res)
    shot(f"{res.key}_sent")
    if not res.check(sent, "Send tapped and the message left the composer"):
        return
    run = w.wait(480, res.key)
    if not res.check(run is not None, "bubble run started"):
        return
    res.check(run["source"] == "Bubble", f"run came from the bubble (source {run['source']})")
    res.tools = names(run)
    res.check(not run["active"], f"run ended ({run['phase']})")
    log(f"  bubble answer: {answer(run)[:300]!r}")
    res.check(bool(answer(run)), "reply in the bubble's conversation")
    shot(f"{res.key}_panel")
    tap("^Close$", wait=1.5)


def s_receiver(res):
    """i. Battery fix check: the boot / clock receiver is on while an automation exists (it was off with none)."""
    before = SETUP.get("receiver_before")
    res.notes.append(f"receiver before any automation: {before}")
    st = state()
    tasks = [t for t in st.get("scheduledTasks", []) if t.get("enabled")]
    now = st.get("systemEventReceiver")
    res.notes.append(f"enabled scheduled tasks: {len(tasks)}; receiver now: {now}")
    if not tasks:
        # The test model did not create one in e: create it the way the agent's tool does, so this check of the
        # receiver does not depend on the model.
        out = call("run_tool", json.dumps({"name": "scheduled_task_create", "args": {"name": "E2E water", "prompt": "Remind me to drink water", "schedule": "daily 09:00"}}))
        res.notes.append(f"created a task with the tool directly: {out[:160]}")
        time.sleep(3)
        st = state()
        tasks = [t for t in st.get("scheduledTasks", []) if t.get("enabled")]
        now = st.get("systemEventReceiver")
    if not res.check(bool(tasks), "an enabled scheduled task exists"):
        return
    res.check(now in ("enabled", "default"), f"receiver enabled while a task exists ({now})")


def s_notification_history(res):
    """j. Battery fix check: skipping progress updates must not lose ordinary notifications in the history."""
    post_notification("-t 'Parcel' tag2 'Your parcel arrives today'")
    found = None
    for _ in range(10):
        time.sleep(2)
        found = next((n for n in state().get("notificationHistory", []) if n.get("title") == "Parcel"), None)
        if found:
            break
    res.notes.append(f"history head: {[n.get('title') for n in state().get('notificationHistory', [])][:5]}")
    res.check(found is not None, "ordinary notification recorded in the history")


def s_today(res):
    """zo. Today: a chat notification posted on the phone is listed under Messages waiting, on the screen too."""
    post_notification("-S messaging --conversation 'E2E Sam' --message 'E2E Sam:Lunch at noon?' -t 'E2E Sam' tag5 'Lunch at noon?'")
    out = ""
    found = False
    for _ in range(10):
        time.sleep(2)
        out = call("today")
        if "E2E Sam" in out:
            found = True
            break
    res.notes.append(f"today: {out[:200]}")
    res.check(found, "the chat is in Today's data")
    launch("today", wait=3)
    shown = on_screen()
    shot(f"e2e_{res.key}_today")
    res.check(any("E2E Sam" in s for s in shown), "the Today screen lists the chat")
    res.check(any(s == "Messages waiting" for s in shown), "under Messages waiting")
    sh("input keyevent KEYCODE_BACK")
    time.sleep(1)
    res.check(app_alive(), "app alive")


def wake_state():
    return state().get("wake", "")


def wait_wake(pattern, timeout=20):
    end = time.time() + timeout
    w = wake_state()
    while time.time() < end:
        w = wake_state()
        if re.search(pattern, w):
            return True, w
        time.sleep(2)
    return False, w


def wake_model_loads():
    """How often the "Hey ATOM" service loaded its models (one log line per load, tag AtomWake)."""
    out = sh("logcat -d -s AtomWake:I")
    return out.count("Wake-word models loaded")


def s_wake_models(res):
    """q. Every "Hey Atom" model stage loads from the installed on-device AI pack and runs once on silence."""
    st = state()
    if not res.check(bool(st.get("packReady")), "on-device AI pack installed (it carries the wake word)"):
        return
    out = call("wake_models")
    log("  " + out)
    res.check("ok:" in out, f"melspectrogram, embedding and classifier load and run on silence ({out})")


def s_your_voice(res):
    """yv. "Teach ATOM your voice", from recordings (the emulator has no voice to hear): a synthetic voice with a
    Caribbean accent that "Hey ATOM" alone hardly hears. Before teaching, its "Hey ATOM"s do not wake it; taught from
    four takes, most do, while other phrases and other voices still do not, also with a video playing out loud."""
    st = state()
    if not res.check(bool(st.get("packReady")), "on-device AI pack installed (it carries the wake word)"):
        return
    folder = os.path.join(HERE, "voice")
    names = sorted(n for n in os.listdir(folder) if n.endswith(".wav"))
    sh(f"run-as {PKG} sh -c 'mkdir -p files/e2e_voice'")
    for n in names:
        with open(os.path.join(folder, n), "rb") as f:
            subprocess.run(["adb", "exec-in", "run-as", PKG, "sh", "-c", f"cat > files/e2e_voice/{n}"],
                           stdin=f, capture_output=True, timeout=60)
    log("  " + call("voice_forget"))
    says = [n for n in names if n.startswith("say")]
    others = [n for n in names if n.startswith("other")]

    def wakes(group, loud=False):
        outs = [call("voice_wake", f"e2e_voice/{n}", _timeout=120, loud=loud) for n in group]
        for n, o in zip(group, outs):
            log(f"  {n}{' (video playing)' if loud else ''}: {o}")
        return sum("wake=true" in o for o in outs), outs

    before, outs = wakes(says)
    if not res.check(all(o.startswith("wake=") for o in outs), f"each recording runs through the wake models ({outs[0][:120]})"):
        return
    res.notes.append(f"before teaching: {before} of {len(says)} woke it")
    out = call("voice_teach", "|".join(f"e2e_voice/{n}" for n in names if n.startswith("teach")), _timeout=180)
    log("  " + out)
    if not res.check(out.startswith("ok: taught 4 takes"), f"taught from all four takes ({out})"):
        return
    after, _ = wakes(says)
    res.notes.append(f"after teaching: {after} of {len(says)}")
    res.check(after >= 3 and after > before, f"taught, most of its \"Hey ATOM\"s wake it: {after} of {len(says)}, was {before}")
    wrong, _ = wakes(others)
    res.check(wrong == 0, f"other phrases and voices do not wake it: {wrong} of {len(others)}")
    loud_wrong, _ = wakes(others, loud=True)
    res.check(loud_wrong == 0, f"with a video playing, other voices do not wake it: {loud_wrong} of {len(others)}")
    loud_right, _ = wakes(says, loud=True)
    res.notes.append(f"with a video playing: {loud_right} of {len(says)}")
    res.check(loud_right >= 2, f"with a video playing, the taught voice still wakes it: {loud_right} of {len(says)}")
    log("  " + call("voice_forget"))
    forgot, outs = wakes(says)
    res.check(forgot == before and "taught=false" in outs[0], f"forgotten: back to how it was before ({forgot} of {len(says)})")
    sh(f"run-as {PKG} sh -c 'rm -r files/e2e_voice'")


def s_hey_atom_charging(res):
    """k. "Hey Atom" and the microphone: paused with the screen off, also while charging unless "While charging" is
    switched on (a phone charging overnight kept the microphone open all night); the notification's "Pause for 1
    hour" releases the microphone with the screen on, and "Listen now" ends the pause."""
    st = state()
    res.notes.append(f"pack ready: {st.get('packReady')}")
    if not res.check(bool(st.get("packReady")), "on-device AI pack installed (it carries the wake word)"):
        return
    sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
    launch(wait=3)  # the microphone service may only start from the foreground
    loads_before = wake_model_loads()
    log("  " + call("hey_atom", "on"))
    ok, w = wait_wake(r"^Listening")
    res.check(ok, f"screen on: listening ({w})")
    try:
        # The notification's two buttons, with the screen on.
        log("  " + call("hey_atom", "pause"))
        ok, w = wait_wake(r"Paused.*hour")
        res.check(ok, f"Pause for 1 hour: paused with the screen on ({w})")
        time.sleep(3)
        held, evidence = mic_in_use()
        res.check(not held, f"paused for an hour: the microphone is released ({evidence})")
        log("  " + call("hey_atom", "listen_now"))
        ok, w = wait_wake(r"^Listening")
        res.check(ok, f"Listen now: listening again ({w})")
        sh("dumpsys battery unplug")
        sh("input keyevent KEYCODE_SLEEP")
        ok, w = wait_wake(r"Paused.*[Ss]creen")
        res.check(ok, f"screen off, on battery: paused ({w})")
        sh("dumpsys battery set ac 1")
        time.sleep(5)
        ok, w = wait_wake(r"Paused.*[Ss]creen", timeout=10)
        res.check(ok, f"screen off, plugged in, While charging off (the default): still paused ({w})")
        log("  " + call("hey_atom", "charging_on"))
        ok, w = wait_wake(r"^Listening")
        res.check(ok, f"screen off, plugged in, While charging on: listening ({w})")
        sh("dumpsys battery set ac 0")
        ok, w = wait_wake(r"Paused")
        res.check(ok, f"screen off, unplugged again: paused ({w})")
        loads = wake_model_loads() - loads_before
        res.check(loads == 1, f"the wake-word models loaded once for every listening session ({loads} loads)")
    finally:
        call("hey_atom", "charging_off")
        sh("dumpsys battery reset")
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
        log("  " + call("hey_atom", "off"))


def mic_in_use():
    """(in use, evidence): ATOM holds the microphone now. App ops marks RECORD_AUDIO "running" while a recording is
    open; the audio service's recording monitor lists the package of every open recording."""
    ops = sh(f"cmd appops get {PKG} RECORD_AUDIO").strip()
    running = bool(re.search(r"RECORD_AUDIO:[^\n]*\brunning\b", ops))
    audio = sh("dumpsys audio")
    m = re.search(r"RecordActivityMonitor.*?(?=\n\S|\Z)", audio, re.S)
    monitor = m.group(0) if m else ""
    listed = PKG in monitor
    lines = [l.strip() for l in ops.splitlines() if "RECORD_AUDIO" in l]
    line = next((l for l in lines if "running" in l), lines[-1] if lines else "no RECORD_AUDIO op")
    return running or listed, f"app ops: {line[:120]}; recording monitor lists ATOM: {listed}"


def mic_services():
    """ATOM's services that may hold the microphone, running now (wake word, Live)."""
    out = sh(f"dumpsys activity services {PKG}")
    return sorted(set(re.findall(r"(WakeWordService|LiveSessionService|\w*Live\w*Service)", out)))


def watch_mic(res, seconds, label):
    """Samples every 3 s for [seconds]; fails if ATOM holds the microphone at any sample."""
    end = time.time() + seconds
    samples, held = 0, []
    while time.time() < end:
        used, why = mic_in_use()
        samples += 1
        if used:
            held.append(why)
        time.sleep(3)
    res.notes.append(f"{label}: microphone held at {len(held)} of {samples} samples")
    res.check(not held, f"{label}: microphone never in use ({samples} samples over {seconds} s)" + (f"; {held[0]}" if held else ""))


def s_mic_off(res):
    """mc. Privacy check: with "Hey ATOM" off, ATOM never holds the microphone: in front, in the background and with the
    screen off. With it on, the same probe sees the microphone in use while listening (so the probe works), and it is
    let go at once when the screen goes off on battery and when "Hey ATOM" is switched off."""
    sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
    log("  " + call("hey_atom", "off"))
    launch(wait=3)
    res.check(not mic_services(), f"no microphone service running ({mic_services()})")
    watch_mic(res, 15, "ATOM in front")
    sh("input keyevent KEYCODE_HOME")
    watch_mic(res, 30, "ATOM in the background")
    try:
        sh("dumpsys battery unplug")
        sh("input keyevent KEYCODE_SLEEP")
        watch_mic(res, 30, "screen off, on battery")
    finally:
        sh("dumpsys battery reset")
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
    res.check(not mic_services(), f"still no microphone service ({mic_services()})")
    if not state().get("packReady"):
        res.notes.append("on-device AI pack not installed: the 'Hey ATOM on' half was not run")
        return
    launch(wait=3)
    log("  " + call("hey_atom", "on"))
    try:
        ok, w = wait_wake(r"^Listening")
        res.check(ok, f"Hey ATOM on: listening ({w})")
        seen = False
        for _ in range(10):
            used, why = mic_in_use()
            if used:
                seen = True
                break
            time.sleep(2)
        res.check(seen, f"Hey ATOM on: the probe sees the microphone in use ({why})")
        sh("dumpsys battery unplug")
        sh("input keyevent KEYCODE_SLEEP")
        ok, w = wait_wake(r"Paused")
        res.check(ok, f"screen off on battery: paused ({w})")
        time.sleep(3)
        used, why = mic_in_use()
        res.check(not used, f"paused: microphone let go ({why})")
    finally:
        sh("dumpsys battery reset")
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
    ok, w = wait_wake(r"^Listening")
    log("  " + call("hey_atom", "off"))
    time.sleep(4)
    used, why = mic_in_use()
    res.check(not used, f"Hey ATOM switched off: microphone let go ({why})")
    res.check(not mic_services(), f"Hey ATOM switched off: no microphone service ({mic_services()})")


def app_uid():
    m = re.search(r"uid:(\d+)", sh(f"cmd package list packages -U {PKG}"))
    return int(m.group(1)) if m else None


def battery_use(uid):
    """ATOM's own use since the last batterystats reset, from the checkin dump: CPU time, wake locks, jobs, alarms
    and the estimated power."""
    out = sh("dumpsys batterystats -c", timeout=90)
    cpu_ms = wl_ms = jobs = wakeups = 0
    mah = 0.0
    for line in out.splitlines():
        f = line.split(",")
        if len(f) < 5 or f[1] != str(uid) or f[2] != "l":
            continue
        try:
            if f[3] == "cpu":
                cpu_ms += int(f[4]) + int(f[5])
            elif f[3] == "wl":
                # name, then full/partial/window times in ms with counts: partial is fields 8.
                wl_ms += int(f[8]) if len(f) > 8 and f[8].isdigit() else 0
            elif f[3] == "jb":
                jobs += int(f[6]) if len(f) > 6 and f[6].isdigit() else 0
            elif f[3] == "wua":
                wakeups += int(f[5]) if len(f) > 5 and f[5].isdigit() else 0
            elif f[3] == "pwi" and f[4] == "uid":
                mah += float(f[5])
        except (ValueError, IndexError):
            pass
    return dict(cpu_ms=cpu_ms, wakelock_ms=wl_ms, jobs=jobs, alarm_wakeups=wakeups, mah=round(mah, 3))


def thread_ticks():
    """{(pid, tid): (process:thread name, CPU clock ticks)} for every thread of ATOM's processes, from /proc."""
    out = sh(
        f"for p in $(pidof {PKG}); do for t in /proc/$p/task/*; do "
        f"echo \"$p $(cat $t/stat 2>/dev/null)\"; done; done"
    )
    ticks = {}
    for line in out.splitlines():
        m = re.match(r"(\d+) (\d+) \((.*)\) \S+ " + r"(?:\S+ ){10}(\d+) (\d+)", line.strip())
        if m:
            ticks[(m.group(1), m.group(2))] = (m.group(3), int(m.group(4)) + int(m.group(5)))
    return ticks


def busiest_threads(before, after, top=5):
    """The threads that used the most CPU between two [thread_ticks] snapshots, in ms (100 ticks a second)."""
    used = []
    for key, (name, t) in after.items():
        d = t - before.get(key, (name, 0))[1]
        if d > 0:
            used.append((d * 10, name))
    used.sort(reverse=True)
    total = sum(ms for ms, _ in used)
    return total, ", ".join(f"{name} {ms} ms" for ms, name in used[:top]) or "none"


def measure_background(res, uid, seconds, label, screen_on):
    sh("dumpsys batterystats --reset")
    t0 = thread_ticks()
    if not screen_on:
        sh("input keyevent KEYCODE_SLEEP")
    time.sleep(seconds)
    # Read before the screen comes back on, so waking the phone is not counted in this part.
    proc_ms, busiest = busiest_threads(t0, thread_ticks())
    wake = wake_state()
    if not screen_on:
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
    use = battery_use(uid)
    per_hour = 3600 / seconds
    res.notes.append(
        f"{label}, {seconds // 60} min: CPU {use['cpu_ms'] / 1000:.1f} s ({use['cpu_ms'] / 10 / seconds:.2f} % of one core), "
        f"wake locks {use['wakelock_ms'] / 1000:.1f} s, jobs {use['jobs']}, alarm wake-ups {use['alarm_wakeups']}, "
        f"estimated {use['mah']} mAh (about {use['mah'] * per_hour:.1f} mAh an hour); "
        f"ATOM's threads {proc_ms} ms before the screen came back (busiest: {busiest}); Hey ATOM: {wake or '-'}"
    )
    log("  " + res.notes[-1])
    use["proc_ms"] = proc_ms
    return use


def s_battery(res):
    """bt. Battery: what ATOM itself uses while it sits in the background, measured by Android's battery statistics.
    Hey ATOM off: 5 minutes with the screen on (another app in front) and 5 with the screen off, on battery. CPU
    must stay under 1 % of one core and wake locks under 30 s. Then, if the pack is installed, 3 minutes with Hey
    ATOM listening, for the comparison (reported, not judged). CPU is judged on ATOM's own threads, read before the screen
    comes back on; Android's battery statistics, also reported, take in waking the phone at the end."""
    uid = app_uid()
    if not res.check(uid is not None, f"ATOM's user id found ({uid})"):
        return
    log("  " + call("hey_atom", "off"))
    launch(wait=5)
    sh("am start -a android.settings.SETTINGS")  # another app in front, ATOM in the background
    time.sleep(3)
    timeout = sh("settings get system screen_off_timeout").strip()
    sh("settings put system screen_off_timeout 1800000")
    try:
        sh("dumpsys battery unplug")
        on = measure_background(res, uid, 300, "Hey ATOM off, screen on", screen_on=True)
        off = measure_background(res, uid, 300, "Hey ATOM off, screen off", screen_on=False)
        for name, use in (("screen on", on), ("screen off", off)):
            # ATOM's own threads, read before the screen comes back on: Android's count also takes in waking the phone.
            res.check(use["proc_ms"] < 3000, f"{name}: CPU under 1 % of one core ({use['proc_ms']} ms in 300 s)")
            res.check(use["wakelock_ms"] < 30000, f"{name}: wake locks under 30 s ({use['wakelock_ms']} ms)")
        if state().get("packReady"):
            sh("dumpsys battery reset")
            sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
            launch(wait=3)
            log("  " + call("hey_atom", "on"))
            wait_wake(r"^Listening")
            sh("am start -a android.settings.SETTINGS")
            sh("dumpsys battery unplug")
            measure_background(res, uid, 180, "Hey ATOM on, screen on", screen_on=True)
    finally:
        sh("dumpsys battery reset")
        sh(f"settings put system screen_off_timeout {timeout or 60000}")
        sh("input keyevent KEYCODE_WAKEUP")
        sh("wm dismiss-keyguard")
        log("  " + call("hey_atom", "off"))
        sh("input keyevent KEYCODE_HOME")


def hey_overlay(event, **fields):
    spec = json.dumps(dict(event=event, **fields), separators=(",", ":"))
    out = call("hey_overlay", spec)
    log(f"  hey_overlay {event}: {out}")
    return out


def hey_state():
    return state().get("heyOverlay") or {}


def wait_hey(pattern, timeout=15, gap=1.0):
    """Polls the overlay's stage until it matches; returns (matched, last state)."""
    end = time.time() + timeout
    while True:
        # Always look once more after the time is up: on a slow machine one call can take longer than the timeout.
        hs = hey_state()
        if re.search(pattern, hs.get("stage", "")):
            return True, hs
        if time.time() >= end:
            return False, hs
        time.sleep(gap)


def hey_windows():
    """Titles of the overlay's windows that exist now (dumpsys window)."""
    out = sh("dumpsys window windows")
    return sorted(set(re.findall(r"AtomHeyAtom(?:Glow)?\b", out)))


def window_frame(title):
    """The frame [left, top, right, bottom] of the window whose title is [title] (dumpsys window), or None."""
    out = sh("dumpsys window windows")
    for block in out.split("Window #"):
        head = block.splitlines()[0] if block.splitlines() else ""
        if re.search(r"\b" + re.escape(title) + r"\}", head):
            m = re.search(r"(?:mFrame|\bframe)=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
            if m:
                return [int(x) for x in m.groups()]
    return None


def resumed_activity():
    out = sh("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -2")
    return out.strip()


def s_hey_atom_overlay(res):
    """r. "Hey ATOM" overlay: the wake word shows the light and the panel over another app (Clock), reads that app once, shows
    the words as they come, runs the command in place (ATOM stays in the background) and shows the result, which stays
    until the user closes it. A miss stays too; closing and a cancel remove the overlay. Driven through the debug hook the wake-word service would call (no microphone)."""
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    # The Clock app below (not Settings: it hides other apps' overlay windows).
    sh("am start -W -a android.intent.action.SHOW_ALARMS")
    time.sleep(3)
    out = hey_overlay("wake")
    if not res.check("shown=true" in out, f"wake word: the overlay takes it ({out})"):
        return
    time.sleep(2)
    hs = hey_state()
    res.notes.append(f"after wake: {hs}")
    res.check(hs.get("stage") == "listening", f"listening ({hs.get('stage')})")
    wins = hey_windows()
    res.check(hs.get("panelWindow") and hs.get("glowWindow") and "AtomHeyAtomGlow" in wins, f"glow and panel windows shown ({wins}, panel {hs.get('panelWindow')})")
    res.check(bool(hs.get("screenApp")) or (hs.get("screenChars") or 0) > 0, f"the app in front was read once at the wake word (app {hs.get('screenApp')}, {hs.get('screenChars')} chars)")
    hey_overlay("level", value=0.7)
    hey_overlay("partial", text="What is")
    hey_overlay("partial", text="What is 2 plus 2")
    ok, hs = wait_hey(r"^partial$", timeout=5)
    res.check(ok and hs.get("words") == "What is 2 plus 2", f"live words shown ({hs.get('words')!r})")
    # A real capture reports its final words within its 10 s limit, and the overlay ends a capture that stays silent
    # longer (its guard). The screenshot below can take the emulator longer than the guard, so while it is taken the
    # words keep coming every few seconds, as a recognizer sends partial results while someone is still speaking.
    still_speaking = threading.Event()

    def keep_speaking():
        while not still_speaking.wait(4):
            hey_overlay("partial", text="What is 2 plus 2")

    speaker = threading.Thread(target=keep_speaking, daemon=True)
    speaker.start()
    try:
        shot(f"e2e_{res.key}_listening")
        known = run_ids()
        freeze_clock()
    finally:
        still_speaking.set()
        speaker.join()
    hey_overlay("partial", text="What is 2 plus 2?")
    out = hey_overlay("final", text="What is 2 plus 2?")
    if not res.check("taken=true" in out, f"the command runs in place ({out})"):
        return
    hs = hey_state()
    res.notes.append(f"screen context sent: {hs.get('sentScreen')}")
    res.check(str(hs.get("sentScreen", "")).startswith("app="), f"what was on screen went with the command ({hs.get('sentScreen')})")
    shot(f"e2e_{res.key}_working")
    seen, run, top = set(), None, ""
    end = time.time() + PACE.scale(480)
    while time.time() < end:
        st = state()
        seen.add((st.get("heyOverlay") or {}).get("stage"))
        runs = [r for r in st.get("runs", []) if r["runId"] not in known and r.get("source") == "Voice"]
        if runs:
            run = max(runs, key=lambda r: r["startedAt"])
            if not top:
                top = resumed_activity()
            if not run["active"]:
                break
        time.sleep(1.5)
    if not res.check(run is not None, "a Voice run started"):
        return
    res.tools = names(run)
    res.notes.append(f"resumed while working: {top}")
    res.check(PKG not in top, "ATOM did not jump to the front while working")
    res.check(not run["active"], f"run ended ({run['phase']})")
    log(f"  answer: {answer(run)[:300]!r}")
    res.check(bool(answer(run)), "an answer")
    notices = " ".join(run.get("savedNotices") or [])
    res.check("used what was on screen" in notices, f"the conversation keeps only a note about the screen ({notices[:160]!r})")
    ok, hs = wait_hey(r"^done$", timeout=4, gap=0.5)
    if ok:
        seen.add("done")
        shot(f"e2e_{res.key}_done")
        res.notes.append(f"result line: {hs.get('result')!r}")
    res.notes.append(f"stages seen while it ran: {sorted(x for x in seen if x)}")
    res.check("working" in seen or "handed_off" in seen, "showed ATOM working")
    res.check("done" in seen, "showed the result")
    # The answer stays until the user closes it (no timer): still there well after the old 6 s fade.
    time.sleep(8)
    hs = hey_state()
    res.check(hs.get("stage") == "done" and bool(hs.get("panelWindow")), f"the answer stays open ({hs.get('stage')}, panel {hs.get('panelWindow')}, windows {hey_windows()})")
    hey_overlay("close")
    ok, hs = wait_hey(r"^hidden$", timeout=4, gap=0.5)
    time.sleep(1)
    res.check(ok and not hey_windows(), f"closing it (Back) removes it ({hs.get('stage')}, windows {hey_windows()})")
    # Didn't catch that: also stays, with the bar to try again, until closed.
    hey_overlay("wake")
    time.sleep(2)
    hey_overlay("missed")
    ok, _ = wait_hey(r"^missed$", timeout=4, gap=0.5)
    res.check(ok, "a miss says it didn't catch that")
    shot(f"e2e_{res.key}_missed")
    time.sleep(5)
    res.check(hey_state().get("stage") == "missed", "and stays until closed")
    hey_overlay("close")
    ok, _ = wait_hey(r"^hidden$", timeout=4, gap=0.5)
    time.sleep(1)
    res.check(ok and not hey_windows(), "closing it removes it")
    # Cancel while listening.
    hey_overlay("wake")
    time.sleep(2)
    hey_overlay("cancel")
    ok, _ = wait_hey(r"^hidden$", timeout=4, gap=0.5)
    time.sleep(1)
    res.check(ok and not hey_windows(), f"cancel closes it ({hey_windows()})")


def wait_voice_run(known, conversation=None, timeout=480):
    """Polls for the newest Voice run not in [known] (in [conversation] when given) until it ends; returns it and the
    overlay stages seen meanwhile. Polls fast, so the overlay's short result stage is caught."""
    seen, run = set(), None
    end = time.time() + PACE.scale(timeout)
    while time.time() < end:
        st = state()
        seen.add((st.get("heyOverlay") or {}).get("stage"))
        runs = [r for r in st.get("runs", []) if r["runId"] not in known and r.get("source") == "Voice"
                and (conversation is None or r["conversationId"] == conversation)]
        if runs:
            run = max(runs, key=lambda r: r["startedAt"])
            if not run["active"]:
                break
        time.sleep(0.5)
    return run, seen


def s_hey_atom_type(res):
    """s. "Hey ATOM" chat bar: typing instead of speaking stops listening and keeps the words heard so far in the field,
    the keyboard types into it, the typed command runs in place like a spoken one, and a follow-up typed under the
    result continues the same conversation."""
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    sh("am start -W -a android.intent.action.SHOW_ALARMS")
    time.sleep(3)
    out = hey_overlay("wake")
    if not res.check("shown=true" in out, f"wake word: the overlay takes it ({out})"):
        return
    time.sleep(2)
    hey_overlay("partial", text="What is 3")
    hey_overlay("type")
    ok, hs = wait_hey(r"^typing$", timeout=5, gap=0.5)
    res.check(ok, f"the bar's field: typing ({hs.get('stage')})")
    res.check(hs.get("draft") == "What is 3", f"the words heard so far fill the field ({hs.get('draft')!r})")
    res.check(hs.get("panelMode") == "Typing", f"the panel takes the keyboard only now ({hs.get('panelMode')})")
    time.sleep(2)
    shown = keyboard_shown()
    res.notes.append(f"keyboard shown: {shown}")
    if shown:
        # The keyboard used to cover the whole card, so the user could not see what they typed.
        card, ime = window_frame("AtomHeyAtom"), window_frame("InputMethod")
        res.notes.append(f"card {card}, keyboard {ime}")
        if card and ime and 0 < ime[3] - ime[1] < 0.7 * ime[3]:  # a keyboard-sized frame, not a full-screen IME window
            res.check(card[3] <= ime[1] + 2, f"the card sits above the keyboard (card bottom {card[3]}, keyboard top {ime[1]})")
    sh("input text '%splus%s3'")
    time.sleep(2)
    hs = hey_state()
    res.check("plus 3" in (hs.get("draft") or ""), f"typed through the keyboard into the field ({hs.get('draft')!r})")
    shot(f"e2e_{res.key}_typing")
    known = run_ids()
    freeze_clock()
    out = hey_overlay("send")
    if not res.check("taken=true" in out, f"Send runs the typed command in place ({out})"):
        return
    top = resumed_activity()
    run, seen = wait_voice_run(known)
    if not res.check(run is not None, "a Voice run started"):
        return
    res.tools = names(run)
    res.check(PKG not in top, f"ATOM stayed in the background ({top[:120]})")
    res.check(not run["active"] and bool(answer(run)), f"run ended with an answer ({run['phase']}: {answer(run)[:120]!r})")
    first = run["conversationId"]
    ok, hs = wait_hey(r"^done$", timeout=4, gap=0.5)
    if not res.check(ok, f"the result shows ({hs.get('stage')}; seen {sorted(x for x in seen if x)})"):
        return
    hey_overlay("type")
    # The keyboard comes up first; on a slow emulator the field can take longer than 4 s to report typing.
    ok, hs = wait_hey(r"^typing$", timeout=round(10 * PACE.factor), gap=0.5)
    res.check(ok and hs.get("continueIn") == first,
              f"the bar on the result asks a follow-up in the same conversation ({hs.get('stage')}, {hs.get('continueIn')})")
    shot(f"e2e_{res.key}_followup")
    known = run_ids()
    freeze_clock()
    out = hey_overlay("send", text="And what is that times 2?")
    res.check("taken=true" in out, f"the follow-up runs in place ({out})")
    run2, _ = wait_voice_run(known, conversation=first)
    res.check(run2 is not None and run2["conversationId"] == first, "the follow-up continued the same conversation")
    if run2:
        res.check(not run2["active"] and bool(answer(run2)), f"follow-up answered ({run2['phase']}: {answer(run2)[:120]!r})")
    # The answer to the follow-up stays open too; closing removes it.
    time.sleep(2)
    res.check(hey_state().get("stage") in ("done", "working", "handed_off"), f"the panel stays with the follow-up ({hey_state().get('stage')})")
    hey_overlay("close")
    ok, _ = wait_hey(r"^hidden$", timeout=4, gap=0.5)
    time.sleep(1)
    res.check(ok and not hey_windows(), "closed")
    # "Hey ATOM" again a moment later continues the same chat; "New chat" starts a new one instead.
    out = hey_overlay("wake", **{"continue": True})
    ok, hs = wait_hey(r"^listening$", timeout=5, gap=0.5)
    res.check(ok and hs.get("continueIn") == first, f"Hey ATOM again continues the same chat ({hs.get('continueIn')})")
    # Straight away: no screenshot in between, which can take the emulator longer than the listening guard.
    hey_overlay("new_chat")
    hs = hey_state()
    res.check(hs.get("stage") == "listening" and hs.get("continueIn") is None, f"New chat starts a new one ({hs.get('stage')}, {hs.get('continueIn')})")
    hey_overlay("cancel")
    wait_hey(r"^hidden$", timeout=4, gap=0.5)


def screen_off():
    sh("svc power stayon false")
    sh("input keyevent KEYCODE_SLEEP")
    time.sleep(2)


def screen_on():
    sh("input keyevent KEYCODE_WAKEUP")
    time.sleep(1)
    sh("wm dismiss-keyguard")
    sh("input keyevent 82")  # menu dismisses a swipe-only keyguard
    time.sleep(2)
    sh("svc power stayon true")


def task_wake_lock():
    """True while Atom's task wake lock is currently held (only the live list, not the wake lock history)."""
    out = sh("dumpsys power")
    m = re.search(r"Wake Locks: size=\d+\n((?:\s+.*\n)*?)\s*\n", out)
    return bool(m) and "atom:task" in m.group(1)


def completed(run):
    return run.get("outcome") == "Completed" or run.get("phase") in ("Done", "Completed")


def service_foreground():
    out = sh(f"dumpsys activity services {PKG} | grep -iE 'AgentService|isForeground'")
    return "AgentService" in out and "isForeground=true" in out


SHELL_TOOLS = ("terminal_run", "terminal_session", "terminal_job_start", "shell")


def check_shell_approvals(res, approvals):
    """A shell-type command's prompt is the tool's own: the whole command ("Run in ...") with the button that allows
    all commands for this task. (4.0.5's tool wrapper dropped it: raw "terminal_run({...})" and no button.)"""
    shell = [a for a in approvals if a.get("tool") in SHELL_TOOLS]
    if not shell:
        res.notes.append("no shell approval was shown")
        return
    bad = [a for a in shell if not (a.get("taskGrantable") and a.get("action", "").startswith("Run in"))]
    res.check(not bad, "shell approvals show the command and offer allow-all-for-this-task"
              + (f": {bad[0].get('tool')} {bad[0].get('action', '')[:120]!r} grantable={bad[0].get('taskGrantable')}" if bad else ""))


def first_activity(w, name, timeout=480):
    return w.wait(timeout, name, until=lambda r: bool(r.get("toolCalls")) or bool(r.get("currentTool")))


def s_screen_off_background(res):
    """m. Screen off mid-task, no screen needed: the run keeps going (foreground service, wake lock) and finishes."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    # The shell is only the payload: m checks that a task keeps running with the screen off. Android's own shell, not
    # the Linux terminal (PRoot does not run under the CI emulator's translation, #62).
    send_prompt("Using Android's own shell (the shell tool, or terminal_run with env \"android\"), not the Linux terminal, "
                "run the command 'sleep 20; echo screen-off-ok', then answer at once with exactly what it printed. "
                "Use no other tool: the screen is not needed.")
    run = first_activity(w, res.key)
    if not res.check(run is not None and run["active"], "run started and is working"):
        return
    screen_off()
    time.sleep(6)
    held, fg = task_wake_lock(), service_foreground()
    res.notes.append(f"screen off: wake lock atom:task held={held}, AgentService foreground={fg}")
    run = w.wait(600, res.key)
    off_end = not "Awake" in sh("dumpsys power | grep -E 'mWakefulness='")
    res.notes.append(f"screen still off when the run ended: {off_end}")
    time.sleep(3)
    released = not task_wake_lock()
    screen_on()
    res.tools = names(run)
    res.check(completed(run), f"run completed with the screen off ({run['phase']}, {run.get('outcome')})")
    res.check("screen-off-ok" in answer(run), "answer has the command's output")
    res.check(held, "partial wake lock held while the screen was off")
    res.check(fg, "foreground service running during the task")
    res.check(released, "wake lock released after the run")
    check_shell_approvals(res, w.approvals)


def notification_texts():
    out = sh("dumpsys notification --noredact")
    return " ".join(re.findall(r"android\.(?:text|title)=(?:String|SpannableString) \(([^)]*)\)", out))


def s_screen_off_ui(res):
    """n. Screen off mid-task while operating apps: the run waits for an unlocked screen instead of failing or
    spinning, says so in its notification, and carries on after unlocking."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send_prompt("Open the Settings app, read its first screen and tell me three of the items listed there.")
    # The screen goes off as soon as the run starts, before its first screen step: a quick model otherwise reads
    # Settings before the screen is off and answers from that, with nothing left to wait for.
    run = w.wait(120, res.key, until=lambda r: bool(r.get("active")))
    if not res.check(run is not None and run["active"], "run started and is working"):
        return
    screen_off()
    waiting, note, lock_while_waiting = False, "", False
    # Spinning means tool calls going on while the run says it waits for the unlock. Steps taken before the wait
    # began (open_app needs no unlocked screen; a slow model may still be on its first step) are not spinning.
    spin, prev_wait, prev_calls = 0, False, 0
    for _ in range(12):  # about a minute with the screen off
        time.sleep(5)
        st = state()
        now = len((w.poll() or run).get("toolCalls", []))
        wait_now = bool(st.get("screenWait"))
        if wait_now and prev_wait:
            spin += now - prev_calls
        if wait_now:
            waiting = True
            lock_while_waiting = lock_while_waiting or task_wake_lock()
        prev_wait, prev_calls = wait_now, now
        texts = notification_texts()
        if "unlocked" in texts:
            note = "Waiting for the screen to be unlocked"
    run = w.poll() or run
    awake = "Awake" in sh("dumpsys power | grep -E 'mWakefulness='")
    phase_off = run["phase"]
    res.notes.append(f"while off: phase {phase_off}, {spin} tool calls while waiting, waiting={waiting}, "
                     f"screen awake at the end={awake}, notification: {note or '-'}")
    screen_on()
    launch(wait=2)
    run = w.wait(600, res.key)
    res.tools = names(run)
    res.check(not awake, "the screen stayed off for the whole minute (nothing woke it)")
    res.check(phase_off != "Failed", "did not fail while the screen was off")
    res.check(spin == 0, f"did not spin while it waited ({spin} calls)")
    res.check(waiting, "waited for the screen to be unlocked")
    res.check(bool(note), "notification said it is waiting for the screen to be unlocked")
    res.check(not lock_while_waiting, "no task wake lock while it waited (the wait is woken by the unlock)")
    res.check(completed(run), f"carried on and completed after unlocking ({run['phase']})")
    res.check(bool(answer(run)), "an answer")


NETWORK_PAGE = re.compile(r"^(Airplane mode|Internet|Hotspot & tethering|SIMs|Mobile network|Calls & SMS|Data Saver)$")
# The same plain wording the app accepts as saying so (Verification.acknowledges), so no note was added then.
NOT_CONFIRMED = re.compile(r"unconfirm|not (been )?(confirm|verif)|(could|can|did)( ?no|n['\u2019])t (confirm|verify|check)|cannot (confirm|verify)|unable to (confirm|verify)|not sure (it|whether|if)", re.I)
TAP_PROMPT = "Open the Settings app and tap Network & internet."
# The model-driven parts of v1 and v2: long enough for the tap and the answer on the runner's CPU, short enough that a
# 3B model wandering on does not push the whole job past its time limit (the tool-alone parts are the core checks).
TASK_PART_S = 420


def network_page_shown():
    """True when the Settings app shows its Network & internet page (its own entries are on screen)."""
    shown = [t or d for _, t, d, _ in ui_nodes() if (t or d)]
    return any(NETWORK_PAGE.match(x.strip()) for x in shown), shown


def fresh_settings():
    """Settings opens on its main list, not on the page an earlier scenario left it on."""
    sh("am force-stop com.android.settings")


def tap_calls(run):
    return [c for c in run.get("toolCalls", []) if c["name"] in ("tap", "long_press")]


def run_tool(name, args=None):
    """One of the app's tools run directly through the debug hook, without a model; its whole result text."""
    return run_tool_spec({"name": name, "args": args or {}})


def run_tool_spec(spec):
    """run_tool with the hook's whole spec: name, args and "confirm" (the answer to any question the call asks,
    default yes; each question asked is listed after the result as "[asked: ...]")."""
    spec = json.dumps(spec, separators=(",", ":"))
    out = sh(f"content call --uri {AUTHORITY} --method run_tool --arg {shlex.quote(spec)}", timeout=120).strip()
    m = re.search(r"result=(.*)}]\s*$", out, re.S)
    return (m.group(1) if m else out).strip()


def tap_network_directly(fault):
    """Settings on its main list, read once, then the tap tool on "Network & internet" (by its text) with [fault]
    tap attempts dropped: the screen tools' own check and retry, with no model involved. Returns the tap's result."""
    fresh_settings()
    log("  open: " + run_tool("open_app", {"app": "Settings"})[:160])
    time.sleep(2)
    screen = run_tool("read_screen")
    log("  read: " + screen[:200].replace("\n", " "))
    log("  fault: " + call("fault", str(fault)))
    try:
        out = run_tool("tap", {"id": "Network & internet"})
    finally:
        log("  fault off: " + call("fault", "0"))
    log("  tap: " + out[:400])
    time.sleep(2)
    return out


def s_verify_recover(res):
    """v1. Verify and recover. First the tap tool alone: the debug fault hook drops its first attempt, as an app that
    ignores a click does; the tool sees that nothing changed, taps again the other way and confirms the page opened.
    Then a real task with the first tap dropped: whatever the small model does, the run may only end Verified when the
    Network & internet page is really on screen."""
    out = tap_network_directly(1)
    res.check("tried again" in out and "and that worked" in out and "Outcome: done" in out,
              "the dropped tap was noticed, retried another way and confirmed")
    ok, shown = network_page_shown()
    if not ok:
        log(f"  on screen: {shown[:30]!r}")
    res.check(ok, "the Network & internet page is on screen after the retried tap")
    shot("e2e_v1_recovered")

    fresh_settings()
    log("  fault: " + call("fault", "1"))
    try:
        run = agent_task(res, TAP_PROMPT, TASK_PART_S, must_finish=False)
    finally:
        log("  fault off: " + call("fault", "0"))
    if run is None:
        return
    taps = tap_calls(run)
    retried = [c for c in taps if "tried again" in (c.get("result") or "")]
    res.notes.append(f"task: {len(taps)} tap calls, {len(retried)} retried; " + " | ".join((c.get("result") or "")[:120] for c in retried[:2]))
    res.check(all((c.get("result") or "").startswith("Outcome: done") for c in retried if "and that worked" in (c.get("result") or "")),
              "every tap that worked on its second try reports done")
    ok, _ = network_page_shown()
    verdict = run.get("verdict") or {}
    res.notes.append(f"task: page on screen {ok}; verdict {verdict.get('status')} - {verdict.get('evidence')}")
    if not run.get("timedOut"):
        res.check(bool(verdict), "the run ended with a task-level check")
    res.check(ok or verdict.get("status") != "Verified", "the run is not Verified unless the page is on screen")


def s_verify_unconfirmed(res):
    """v2. Never "done" unchecked. First the tap tool alone with every attempt dropped: it reports "submitted,
    unconfirmed" after trying both ways. Then a real task with every tap dropped: unless the page is reached another
    way, the run must not end Verified and its answer must say plainly what it could not confirm."""
    out = tap_network_directly(60)
    res.check(out.startswith("ok: Outcome: submitted, unconfirmed") and "neither changed the screen" in out,
              "a tap that lands neither way reports submitted, unconfirmed")

    fresh_settings()
    log("  fault: " + call("fault", "60"))
    try:
        run = agent_task(res, TAP_PROMPT, TASK_PART_S, must_finish=False)
    finally:
        log("  fault off: " + call("fault", "0"))
    if run is None:
        return
    taps = tap_calls(run)
    res.notes.append(f"{len(taps)} tap calls; results: " + " | ".join((c.get("result") or "")[:90] for c in taps[:4]))
    res.check(not any((c.get("result") or "").startswith("Outcome: done") for c in taps), "no dropped tap was reported done")
    ok, _ = network_page_shown()
    verdict = run.get("verdict") or {}
    res.notes.append(f"verdict: {verdict.get('status')} - {verdict.get('evidence')}")
    if run.get("timedOut"):
        res.notes.append("the run did not end in time, so there is no verdict or answer to check")
        return
    if ok:
        res.notes.append("the page was reached another way (not by a tap); a Verified result is fine then")
        return
    res.check(verdict.get("status") in ("NotVerified", "Failed"), "the result is not Verified")
    res.check(NOT_CONFIRMED.search(answer(run)) is not None, "the answer says plainly what could not be confirmed")


def pointer_state():
    return state().get("tapPointer") or {}


def s_tap_pointer(res):
    """p1. Show where ATOM taps: during a task that taps, the run overlay's pointer is aimed at each element before it
    is tapped (and the run waits for it), and once the run is over nothing listens any more (battery rule)."""
    fresh_settings()
    before = pointer_state().get("aims", 0)
    # What is checked is the pointer on each tap, not whether the small model stops in time.
    run = agent_task(res, TAP_PROMPT, TASK_PART_S, must_finish=False)
    if run is None:
        return
    taps = [c for c in tap_calls(run) if (c.get("result") or "").startswith("Outcome:")]
    if not res.check(bool(taps), f"tapped ({len(taps)} taps that ran)"):
        return
    time.sleep(2)  # the overlay hears that the run ended through the same runs flow as the chat
    after = pointer_state()
    aimed = after.get("aims", 0) - before
    res.check(aimed >= len(taps), f"the pointer was aimed before each tap ({aimed} aims for {len(taps)} taps)")
    res.check(after.get("listening") is False, "the pointer listens no more once the run is over")


def guide_state():
    return state().get("guide") or {}


def wait_guide_mark(timeout, before_shown):
    """The show-me step on screen once a new one is up (read from the app's state, never a UI dump: a dump would hold
    ATOM's accessibility service off while the step waits for the tap), or None."""
    end = time.time() + timeout
    while time.time() < end:
        g = guide_state()
        m = g.get("mark")
        if m and g.get("shown", 0) > before_shown:
            return m
        time.sleep(0.4)
    return None


def guide_in_background(args):
    """guide_step run through the debug hook on its own thread (it waits for the user's tap); returns a dict that gets
    the result text and how long the call took."""
    out = {}

    def go():
        t0 = time.time()
        out["text"] = run_tool("guide_step", args)
        out["s"] = round(time.time() - t0, 2)

    th = threading.Thread(target=go, daemon=True)
    th.start()
    out["thread"] = th
    return out


def s_guide(res):
    """gd. Show me how: guide_step rings one element on the real screen, ATOM taps nothing, and the step ends when the
    user taps that element (an adb tap stands in for the finger): the result says so and carries the next screen.
    A second step ends at once when the user speaks (measured), and a third when nobody taps in time. No model."""
    if not ensure_accessibility(wait_s=10):
        res.check(False, "accessibility service connected")
        return
    fresh_settings()
    log("  open: " + run_tool("open_app", {"app": "Settings"})[:160])
    time.sleep(2)
    screen = run_tool("read_screen")
    log("  read: " + screen[:200].replace("\n", " "))
    g0 = guide_state()
    aims0 = pointer_state().get("aims", 0)
    # Step 1: ring "Network & internet", then the user's own tap on it.
    job = guide_in_background({"id": "Network & internet", "say": "Tap Network & internet", "wait_s": 60})
    t0 = time.time()
    mark = wait_guide_mark(20, g0.get("shown", 0))
    if not res.check(mark is not None, "a ring came up on the screen"):
        job["thread"].join(70)
        res.notes.append("guide_step: " + (job.get("text") or "")[:300])
        return
    res.notes.append(f"ring up after {time.time() - t0:.1f}s on {mark.get('label')!r} at {mark['left']},{mark['top']},{mark['right']},{mark['bottom']}")
    res.check("network" in (mark.get("label") or "").lower(), "the ring is on Network & internet")
    res.check(mark["right"] > mark["left"] and mark["bottom"] > mark["top"], "the ring has the element's bounds")
    time.sleep(2.5)
    capture.shot_only("e2e_gd_ring")
    still = guide_state().get("mark")
    res.check(still is not None and still.get("seq") == mark.get("seq"), "the ring waits (nothing moved on by itself)")
    res.check(pointer_state().get("aims", 0) == aims0, "ATOM aimed no tap of its own")
    x, y = (mark["left"] + mark["right"]) // 2, (mark["top"] + mark["bottom"]) // 2
    t_tap = time.time()
    sh(f"input tap {x} {y}")
    job["thread"].join(40)
    text = job.get("text") or ""
    log("  step 1: " + text[:400].replace("\n", " "))
    res.notes.append(f"step 1 result back {time.time() - t_tap:.1f}s after the adb tap was sent (adb round trips included); "
                     f"in the app, {guide_state().get('lastHandOffMs')} ms from the tap seen to the next screen read")
    res.check(text.startswith("ok: Step 1 done"), "the step ended when the user tapped the ringed element")
    res.check("fresh ids" in text, "the result carries the next screen")
    g1 = guide_state()
    res.check(g1.get("mark") is None, "the ring is gone after the tap")
    res.check(g1.get("stepsDone", 0) > g0.get("stepsDone", 0), f"counted as done ({g1.get('lastEnd')})")

    # Step 2: the user speaks while the step waits: it ends at once.
    job = guide_in_background({"say": "Scroll down a little", "wait_s": 60})
    mark = wait_guide_mark(20, g1.get("shown", 0))
    if res.check(mark is not None, "the second step came up"):
        time.sleep(1.0)
        t_say = time.time()
        log("  interrupt: " + call("guide_interrupt", "just do it"))
        job["thread"].join(30)
        text = job.get("text") or ""
        took = time.time() - t_say
        log("  step 2: " + text[:300].replace("\n", " "))
        res.notes.append(f"step 2 result back {took:.2f}s after the words were sent (adb round trips included); "
                         f"in the app, {guide_state().get('lastHandOffMs')} ms from the words to the hand-off")
        res.check(re.match(r"ok: Step \d+ stopped", text) is not None and "just do it" in text, "the step stopped and passed on what the user said")
        res.check(guide_state().get("mark") is None, "the ring is gone at once")

    # Step 3: nobody taps: the step ends on its own after its time.
    g2 = guide_state()
    job = guide_in_background({"say": "Tap anything", "wait_s": 5})
    job["thread"].join(40)
    text = job.get("text") or ""
    log("  step 3: " + text[:300].replace("\n", " "))
    res.check("did not tap" in text and "within 5 s" in text, "a step nobody taps ends after its time")
    res.check(guide_state().get("lastEnd") == "timed out" and guide_state().get("shown", 0) > g2.get("shown", 0), "and says so")
    sh("input keyevent KEYCODE_HOME")


GUIDE_PROMPT = "Show me how to turn on dark mode"


def s_guide_model(res):
    """gm (optional: depends on the small test model). "Show me how to turn on dark mode" from Settings: ATOM rings an
    element on the real screen (Display, Dark theme...) instead of tapping, and the dark theme stays as it was. The
    harness taps up to two rings as the user would, then stops the run."""
    sh("cmd uimode night no")
    fresh_settings()
    run_tool("open_app", {"app": "Settings"})
    time.sleep(2)
    if not state().get("accessibility"):
        ensure_accessibility(wait_s=10)
    g0 = guide_state()
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send_prompt(GUIDE_PROMPT)
    start = time.time()
    # The chat opened over Settings for the prompt: the model opens Settings again and rings an element there.
    marks = []
    shown = g0.get("shown", 0)
    run = None
    while time.time() - start < PACE.scale(TASK_PART_S) and len(marks) < 2:
        run = w.poll()
        g = guide_state()
        m = g.get("mark")
        if m and g.get("shown", 0) > shown:
            shown = g.get("shown", 0)
            marks.append(m)
            log(f"  ring {len(marks)} after {time.time() - start:.0f}s: {m.get('label')!r} \"{m.get('caption')}\" at {m['left']},{m['top']},{m['right']},{m['bottom']}")
            if len(marks) == 1:
                capture.shot_only("e2e_gm_ring")
            time.sleep(1.5)
            if m.get("right", 0) > m.get("left", 0):
                sh(f"input tap {(m['left'] + m['right']) // 2} {(m['top'] + m['bottom']) // 2}")
            else:
                sh("input swipe 540 1700 540 900 400")
        if run and not run["active"]:
            break
        time.sleep(1)
    if run and run["active"]:
        log("  stopping the run: " + call("stop", run["conversationId"]))
        run = w.wait(90, res.key)
    if run is None:
        res.check(False, "no run started")
        return
    res.tools = names(run)
    res.notes.append(f"rings: {[(m.get('label'), m.get('caption')) for m in marks]}")
    res.check(any(m.get("right", 0) > m.get("left", 0) for m in marks), "ATOM rang an element on the screen")
    if marks:
        words = " ".join(((m.get("label") or "") + " " + (m.get("caption") or "")) for m in marks).lower()
        res.check(any(k in words for k in ("display", "dark", "theme")), "on the way to the dark theme (Display or Dark theme)")
    acted = [c for c in run.get("toolCalls", []) if c["name"] in ("tap", "long_press", "type_text", "set_dark_mode", "set_toggle", "swipe", "scroll")
             and not c.get("isError")]
    res.check(not acted, f"ATOM tapped or changed nothing itself ({[c['name'] for c in acted]})")
    refused = [c for c in run.get("toolCalls", []) if (c.get("result") or "").startswith("Not done: show-me mode")]
    if refused:
        res.notes.append(f"{len(refused)} acting calls refused by show-me mode")
    night = sh("cmd uimode night").strip()
    res.notes.append(f"dark theme after: {night}")
    sh("cmd uimode night no")
    sh("input keyevent KEYCODE_HOME")


def boot_receiver_enabled():
    """True when the system would deliver BOOT_COMPLETED to Atom's receiver (only enabled receivers are listed)."""
    out = sh("cmd package query-receivers --components -a android.intent.action.BOOT_COMPLETED")
    return f"{PKG}/atom.automation.system.SystemEventReceiver" in out


def s_reboot(res):
    """l. Battery fix check: after a reboot the receiver is still on, Atom starts for BOOT_COMPLETED and re-arms."""
    tasks = [t for t in state().get("scheduledTasks", []) if t.get("enabled")]
    if not tasks:
        # The scenarios that make one may run on another CI machine: make it the way the agent's tool does.
        out = call("run_tool", json.dumps({"name": "scheduled_task_create", "args": {"name": "E2E water", "prompt": "Remind me to drink water", "schedule": "daily 09:00"}}))
        res.notes.append(f"created a task with the tool directly: {out[:160]}")
        time.sleep(3)
        tasks = [t for t in state().get("scheduledTasks", []) if t.get("enabled")]
    if not res.check(bool(tasks), f"an enabled scheduled task exists before the reboot ({len(tasks)})"):
        return
    res.notes.append(f"before reboot: boot receiver enabled={boot_receiver_enabled()}")
    adb("reboot", timeout=60)
    time.sleep(10)
    adb("wait-for-device", timeout=300)
    end = time.time() + 300
    while time.time() < end and sh("getprop sys.boot_completed").strip() != "1":
        time.sleep(5)
    time.sleep(PACE.scale(30))  # BOOT_COMPLETED is delivered after boot_completed is set; a slow machine takes longer
    res.check(boot_receiver_enabled(), "receiver still enabled after the reboot")
    alive = app_alive()
    res.notes.append(f"Atom process after boot (started by BOOT_COMPLETED): {alive}")
    alarms = sh("dumpsys alarm")
    res.check(PKG in alarms, "Atom's alarm is armed again after the reboot")
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")


# ------------------------------------------------------------------ pro-user scenarios (t and later)
#
# What a demanding user does over a day: turns the phone, switches dark mode, kills the app mid-task, stops a run and
# carries on, goes offline, sets alarms and timers, checks for updates, denies permissions, closes the "Hey ATOM" panel
# while it works and keeps a long conversation going. Checks are on device and app state, never on exact wording.

PORTRAIT, LANDSCAPE = 0, 1
CONVERSATION_EXTRA = "atom.overlay.EXTRA_CONVERSATION_ID"


def rotate(r):
    """Fixed rotation, as a user turning the phone with auto-rotate on would get."""
    sh("settings put system accelerometer_rotation 0")
    sh(f"settings put system user_rotation {r}")
    time.sleep(4)


def type_text(text):
    """Types [text] into the focused field (spaces as %s, as `input text` needs)."""
    sh("input text " + shlex.quote(text.replace(" ", "%s")))
    time.sleep(1.5)


def type_steadily(text, field=None, timeout=20, chunk=4):
    """Types [text] a few characters at a time into the composer, waiting for each piece to show before the next. On
    the CI emulator (the app runs through ARM translation on a CPU shared with the model) a key can take a second or
    more while a run is active, and Android's input dispatcher drops keys that waited more than 10 s ("Dropped event
    because it is stale"), so one long `input text` loses its tail. Returns the composer text at the end."""
    field = field or composer_field
    for attempt in range(3):
        shown = _type_pieces(text, field, timeout, chunk)
        if text in shown:
            return shown
        log(f"  typed {text!r} but the field holds {shown!r}; clearing it and typing again")
        sh("input keycombination 113 29")  # Ctrl+A
        sh("input keyevent KEYCODE_DEL")
        time.sleep(2)
        left = (field() or ("", None))[0]
        if left:
            sh("input keyevent KEYCODE_MOVE_END " + " ".join(["67"] * (len(left) + 2)))
            time.sleep(len(left) * 0.3 + 2)
    return shown


def _type_pieces(text, field, timeout, chunk):
    shown = ""
    for i in range(0, len(text), chunk):
        piece = text[i:i + chunk]
        sh("input text " + shlex.quote(piece.replace(" ", "%s")))
        want = text[: i + len(piece)].rstrip()
        end = time.time() + timeout
        while time.time() < end:
            f = field()
            shown = f[0] if f else ""
            if shown.rstrip().endswith(want[-12:]):
                break
            time.sleep(0.5)
    return shown


def composer_field():
    """The chat composer: (text, bounds) or None. The drawer has its own search field (composed while closed, and
    shown beside the chat in landscape), so the composer is the widest on-screen EditText, then the lowest."""
    fields = [(t or "", b) for c, t, d, b in ui_nodes() if b and "EditText" in c and b[0] >= 0 and b[2] > b[0] and b[3] > b[1]]
    return max(fields, key=lambda f: (f[1][2] - f[1][0], f[1][3])) if fields else None


def open_home_chat(tries=4):
    """Opens ATOM on its chat, as a user does. ATOM is one task (singleTask): opened again it comes back on the
    screen it last showed, such as the Floating assistant page scenario h opened or the site preview p left, so Back
    is pressed until the chat (its Conversations button and composer) shows. Returns the composer, or None."""
    launch(wait=4)
    for _ in range(tries):
        f = composer_field()
        if f is not None and find("^Conversations$"):
            return f
        if PKG not in resumed_activity():
            launch(wait=3)
            continue
        log(f"  not on the chat ({on_screen()[:4]!r}); pressing Back")
        capture.back(wait=2)
    f = composer_field()
    return f if f is not None and find("^Conversations$") else None


def wake_screen():
    """An agent may have locked the phone (global_action lock_screen); a user wakes it before typing."""
    if "Awake" not in sh("dumpsys power | grep -E 'mWakefulness='"):
        screen_on()
    sh("wm dismiss-keyguard")
    # ... or pulled down the shade (global_action notifications).
    sh("cmd statusbar collapse")


def clear_composer():
    f = composer_field()
    if not f:
        return
    tap_bounds(f[1])
    time.sleep(1)
    sh("input keycombination 113 29")  # Ctrl+A
    sh("input keyevent KEYCODE_DEL")
    time.sleep(1)
    if keyboard_shown():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)


def chat_send(res, text, known=None):
    """Types [text] into the open chat's composer and taps Send, as a user does. True when a new run started (or,
    without [known], when the text left the composer). Send is tapped again only while no run started: a second tap
    on a running chat would be its Stop."""
    wake_screen()
    f = composer_field()
    if f is None and find("^Allow Notifications\\?$") and find("^Not now$"):
        # A notifications prompt queued while the permission was off can show after it was granted again (#68).
        res.notes.append("an 'Allow Notifications?' prompt covered the chat (#68); answered Not now")
        tap("^Not now$", wait=2)
        f = composer_field()
    if f is None:
        res.notes.append("no composer on screen")
        shot(f"{res.key}_no_composer")
        return False
    tap_bounds(f[1])
    time.sleep(1.5)
    shown = type_steadily(text)
    if text not in shown:
        log(f"  the composer holds {shown!r} after typing {text!r}")
    for attempt in range(2):
        send = find("^Send$") or find("^Queue message$")
        if send is None:
            if keyboard_shown():
                sh("input keyevent KEYCODE_BACK")
                time.sleep(2)
            continue
        tap_bounds(send)
        if known is not None:
            end = time.time() + 15
            while time.time() < end:
                if run_ids() - set(known):
                    if keyboard_shown():
                        sh("input keyevent KEYCODE_BACK")
                    return True
                time.sleep(1.5)
        time.sleep(2.5)
        after = composer_field()
        if after is None or text.split()[0] not in (after[0] or ""):
            if keyboard_shown():
                sh("input keyevent KEYCODE_BACK")
                time.sleep(1)
            return True
        log(f"  the message is still in the composer after tapping Send ({after})")
        if keyboard_shown():
            sh("input keyevent KEYCODE_BACK")
            time.sleep(2)
    return False


def open_conversation(conversation_id, wait=5):
    sh(f"am start -n {ACTIVITY} --es {CONVERSATION_EXTRA} {conversation_id}")
    time.sleep(wait)


def saved_file(path):
    """A file under the app's files/ folder as saved, opened from its at-rest encryption by the debug provider ("" when
    it is missing). The raw file on disk is sealed, so `run-as cat` would only show ciphertext."""
    try:
        return adb("exec-out", "content", "read", "--uri", f"{AUTHORITY}/plain/{path}", timeout=60).decode(errors="replace")
    except Exception as e:
        log(f"saved file {path} unreadable: {e}")
        return ""


def saved_conversation(conversation_id):
    return saved_file(f"atom4_conversations/{conversation_id}.json")


def on_screen():
    return [t or d for _, t, d, _ in ui_nodes() if (t or d)]


def follow_up(res, conversation_id, text, timeout=480):
    """Sends [text] from the chat composer of [conversation_id] and waits for that run. Returns the run or None."""
    wake_screen()
    open_conversation(conversation_id)
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    if not res.check(chat_send(res, text, known), f"typed {text!r} into the composer and sent it"):
        return None
    run = w.wait(timeout, res.key)
    if run is None:
        res.check(False, f"no run started for {text!r}")
        return None
    log(f"  answer: {answer(run)[:300]!r}")
    return run


def network(on):
    for svc in ("wifi", "data"):
        sh(f"svc {svc} {'enable' if on else 'disable'}")
    time.sleep(8 if on else 4)


def model_reachable():
    out = sh("toybox nc -z -w 3 10.0.2.2 8080 && echo open || echo closed")
    return "open" in out


def s_rotate_theme(res):
    """t. Turning the phone and switching dark mode: a typed draft survives, the app stays up, and a task that is
    running while the phone turns and the theme flips still finishes, with its answer on screen."""
    try:
        f = open_home_chat()
        if not res.check(f is not None, "chat composer on screen"):
            shot(f"{res.key}_no_composer")
            return
        draft = "draft survives rotation"
        log(f"  edit fields: {[(t, b) for c, t, d, b in ui_nodes() if 'EditText' in c]}")
        tap_bounds(f[1])
        time.sleep(1.5)
        # Steady typing: one long `input text` lost its tail on a slow machine ("draft survives rota", run 53196479912).
        type_steadily(draft)
        shot(f"e2e_{res.key}_typed")
        if keyboard_shown():
            sh("input keyevent KEYCODE_BACK")
            time.sleep(1)
        f = composer_field()
        res.check(f is not None and draft in f[0], f"draft typed ({f and f[0]!r})")
        rotate(LANDSCAPE)
        f = composer_field()
        shot(f"e2e_{res.key}_landscape")
        res.check(app_alive(), "app alive after turning to landscape")
        res.check(f is not None and draft in f[0], f"draft kept in landscape ({f and f[0]!r})")
        sh("cmd uimode night yes")
        time.sleep(5)
        f = composer_field()
        shot(f"e2e_{res.key}_landscape_dark")
        res.check(f is not None and draft in f[0], f"draft kept after switching to dark mode ({f and f[0]!r})")
        rotate(PORTRAIT)
        sh("cmd uimode night no")
        time.sleep(5)
        f = composer_field()
        res.check(f is not None and draft in f[0], f"draft kept after turning back and switching to light ({f and f[0]!r})")
        clear_composer()
        # A task running while the phone turns and the theme flips.
        known = run_ids()
        w = Watch(known)
        freeze_clock()
        send_prompt("Reply with just the word OK.")
        run = w.wait(60, res.key, until=lambda r: r["active"])
        if not res.check(run is not None, "run started"):
            return
        for r, night in ((LANDSCAPE, "yes"), (PORTRAIT, "no"), (LANDSCAPE, "no")):
            rotate(r)
            sh(f"cmd uimode night {night}")
            time.sleep(3)
        rotate(PORTRAIT)
        run = w.wait(600, res.key)
        res.tools = names(run)
        res.check(completed(run), f"the task finished across rotations and theme switches ({run['phase']}, {run.get('outcome')})")
        text = answer(run)
        res.check(bool(text), f"an answer ({text[:80]!r})")
        time.sleep(3)
        shown = on_screen()
        log(f"  on screen: {shown[:30]!r}")
        word = (re.findall(r"[A-Za-z]{2,}", text) or [""])[0]
        res.check(bool(word) and any(word in s for s in shown), f"the answer is shown in the chat after the rotations ({word!r})")
        res.check(app_alive(), "app process alive")
    finally:
        sh("cmd uimode night no")
        rotate(PORTRAIT)
        sh("settings put system accelerometer_rotation 0")


def s_kill_reopen(res):
    """u. The app is killed in the middle of a task and opened again: the conversation keeps the request and says it
    was interrupted, nothing is stuck as running, the request is not sent again, and the conversation carries on."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    prompt = "Check the device status, then list my installed apps, then tell me the battery level and the time."
    # A new task of its own, as a voice command or a shortcut starts ATOM.
    sh(f"am start -f 0x10008000 -n {ACTIVITY} -a android.intent.action.MAIN --es atom.app.debug.EXTRA_RUN_PROMPT {shlex.quote(prompt)}")
    run = first_activity(w, res.key)
    if not res.check(run is not None and run["active"], "run started and is working"):
        return
    conv = run["conversationId"]
    pid = sh(f"pidof {PKG}").strip()
    log(f"  killing the app mid-task ({run['phase']}, {len(run.get('toolCalls', []))} tool calls, pid {pid})")
    sh(f"am force-stop {PKG}")
    time.sleep(3)
    # The system may start the process again at once to rebind the accessibility service: a new pid is fine.
    after = sh(f"pidof {PKG}").strip()
    res.check(after != pid, f"the app process was killed (pid {pid} -> {after or 'none'})")
    # Back the way a user comes back: Recents, the newest card.
    sh("input keyevent KEYCODE_APP_SWITCH")
    time.sleep(3)
    shot(f"e2e_{res.key}_recents")
    sh("input tap 540 1100")
    time.sleep(8)
    via = "Recents"
    if not app_alive() or PKG not in resumed_activity():
        via = "the launcher icon"
        sh(f"monkey -p {PKG} -c android.intent.category.LAUNCHER 1")
        time.sleep(8)
    res.notes.append(f"reopened from {via}")
    res.check(app_alive() and PKG in resumed_activity(), f"ATOM is open again ({resumed_activity()[:120]})")
    time.sleep(15)
    st = state()
    again = [r for r in st.get("runs", []) if r.get("active")]
    res.check(not again, f"nothing runs after reopening (the request was not sent again): {[(r['phase'], r.get('title')) for r in again]}")
    raw = saved_conversation(conv)
    res.check("Check the device status" in raw, "the conversation was saved with the request")
    res.check("Interrupted" in raw, "the conversation says the task was interrupted")
    journal = sh(f"run-as {PKG} ls files/atom4_run-journal 2>/dev/null")
    res.check(conv not in journal, "the run's checkpoint was folded back in (no journal left)")
    open_conversation(conv)
    shown = on_screen()
    shot(f"e2e_{res.key}_reopened")
    res.check(not any("is working" in s for s in shown), "the composer is not stuck on 'working'")
    run2 = follow_up(res, conv, "Reply with just the word OK.")
    if run2:
        res.tools = names(run) + names(run2)
        res.check(run2["conversationId"] == conv, "the follow-up continued the same conversation")
        res.check(completed(run2) and bool(answer(run2)), f"the follow-up finished with an answer ({run2['phase']})")


def s_stop_continue(res):
    """v. Stop from the chat's own Stop button mid-task, then carry on in the same conversation: the run is marked
    stopped, the running-task notification goes away, and the next message runs normally."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send_prompt("Check the device status, then list my installed apps, then write a long, detailed report about them.")
    run = first_activity(w, res.key)
    if not res.check(run is not None and run["active"], "run started and is working"):
        return
    conv = run["conversationId"]
    wake_screen()
    open_conversation(conv, wait=3)
    stop = None
    for _ in range(5):
        stop = find("^Stop$") or find("^Stop the running task$")
        if stop:
            break
        # A step that asks first (keeping a memory, say) puts its approval sheet over the chat and its Stop button.
        # Denying it lets the run carry on, and the Stop button shows again.
        deny = find("^Deny$") if find("^Allow this action\\?$") else None
        if deny:
            log("  an approval sheet covers the chat; denying it")
            tap_bounds(deny)
        time.sleep(2)
    shot(f"e2e_{res.key}_running")
    if not res.check(stop is not None, "the chat shows a Stop button while it works"):
        call("stop", conv)
    else:
        tap_bounds(stop)
    run = w.wait(120, res.key)
    res.check(not run["active"], f"run ended ({run['phase']})")
    res.check(run["phase"] == "Cancelled" or run.get("outcome") == "Cancelled", f"marked stopped ({run['phase']}, {run.get('outcome')})")
    time.sleep(8)
    texts = notification_texts()
    res.check("Check the device status" not in texts and not service_foreground(), "the running-task notification is gone after the stop")
    shown = on_screen()
    res.check(not any("is working" in s for s in shown), "the composer is no longer 'working'")
    # After a stop the small test AI reads the whole chat again (about 5,000 tokens): over 9 minutes on a slow test
    # machine (9 tokens a second), more than the usual 480 s.
    run2 = follow_up(res, conv, "Reply with just the word OK.", timeout=900)
    if run2:
        res.tools = names(run) + names(run2)
        res.check(run2["conversationId"] == conv, "the next message continued the stopped conversation")
        res.check(completed(run2) and bool(answer(run2)), f"and finished with an answer ({run2['phase']})")
        time.sleep(8)
        res.check(not service_foreground(), "no foreground service once nothing runs")


def s_offline(res):
    """w. No network: a task ends with a plain error instead of hanging, About says it could not check, and once the
    network is back the same conversation works again."""
    try:
        network(False)
        reach = model_reachable()
        res.notes.append(f"model server reachable with Wi-Fi and data off: {reach}")
        if reach:
            res.notes.append("the emulator still reaches the runner with the network off; the offline part is not meaningful")
        known = run_ids()
        w = Watch(known)
        freeze_clock()
        t0 = time.time()
        send_prompt("Reply with just the word OK.")
        run = w.wait(300, res.key)
        if not res.check(run is not None, "run started"):
            return
        took = time.time() - t0
        res.check(not run["active"] and not run.get("timedOut"), f"the run ended on its own offline ({run['phase']}, {took:.0f}s)")
        res.check(took < 240, f"it gave up within 4 minutes ({took:.0f}s)")
        # The error the chat shows is an error entry in the transcript (run.error is often empty).
        shown_errors = [m.get("text") or "" for m in run.get("messages", []) if m.get("isError")]
        err = " ".join([run.get("error") or "", run.get("notice") or ""] + shown_errors).strip()
        log(f"  offline error: {err[:300]!r}")
        res.check(run["phase"] == "Failed" or bool(err), f"marked failed with a reason ({run['phase']}: {err[:160]!r})")
        res.check(bool(re.search(r"network|connect|offline|internet|reach", err, re.I)), "the reason says it is a network problem")
        res.check(app_alive(), "app alive offline")
        open_conversation(run["conversationId"])
        shot(f"e2e_{res.key}_offline_chat")
        conv = run["conversationId"]
        launch("general/about", wait=3)
        status = None
        for _ in range(10):
            status = next((s for s in on_screen() if re.search(r"Couldn.t check|Already on|Update available|Checking", s)), None)
            if status and "Checking" not in status:
                break
            time.sleep(2)
        shot(f"e2e_{res.key}_about_offline")
        res.check(status is not None and "Checking" not in status, f"About finished its update check offline ({status!r})")
        if not reach:
            res.check(status is not None and "No connection" in status, f"and says there is no connection ({status!r})")
        capture.back()
    finally:
        network(True)
    for _ in range(10):
        if model_reachable():
            break
        time.sleep(3)
    run2 = follow_up(res, conv, "Reply with just the word OK.")
    if run2:
        res.tools = names(run2)
        res.check(completed(run2) and bool(answer(run2)), f"back online, the same conversation answers ({run2['phase']}: {answer(run2)[:80]!r})")


def next_alarm():
    out = call("run_tool", json.dumps({"name": "alarms_and_timers", "args": {}}))
    log(f"  alarms_and_timers: {out[:300]}")
    return out


def s_alarm_timer(res):
    """x. Alarms and timers: "Set an alarm for 7:30 am" becomes the phone's next alarm; "Set a timer for 5 minutes"
    starts one in the clock app."""
    run = agent_task(res, "Set an alarm for 7:30 am.", 480)
    if run is None:
        return
    calls = [c for c in run.get("toolCalls", []) if c["name"] == "set_alarm"]
    res.check(bool(calls), f"set_alarm called ({names(run)})")
    res.check(any(re.search(r'"hour"\s*:\s*7\b', c.get("args", "")) and re.search(r'"minute"\s*:\s*30\b', c.get("args", "")) for c in calls),
              f"for 07:30 ({[c.get('args') for c in calls]})")
    out = next_alarm()
    res.check("07:30" in out or "7:30" in out, "07:30 is the phone's next alarm")
    shot(f"e2e_{res.key}_alarm")
    tools = names(run)
    run = agent_task(res, "Set a timer for 5 minutes.", 480)
    if run is None:
        return
    res.tools = tools + names(run)
    calls = [c for c in run.get("toolCalls", []) if c["name"] == "set_timer"]
    res.check(bool(calls), f"set_timer called ({names(run)})")
    res.check(any(re.search(r'"seconds"\s*:\s*300\b', c.get("args", "")) for c in calls), f"for 300 s ({[c.get('args') for c in calls]})")
    res.check(any(not c.get("isError") for c in calls), "the clock app took the timer")
    clock = sh("dumpsys notification --noredact | grep -iE -A3 'pkg=com.google.android.deskclock' | grep -iE 'pkg=|flags=|ongoing' | head -8")
    res.notes.append(f"clock notifications: {' | '.join(l.strip()[:160] for l in clock.strip().splitlines())}")
    shot(f"e2e_{res.key}_timer")
    # Leave no ringing alarm or timer for later scenarios.
    call("run_tool", json.dumps({"name": "change_alarm", "args": {"action": "dismiss_timer"}}))
    sh("input keyevent KEYCODE_HOME")


def about_status(timeout=40):
    status = None
    end = time.time() + timeout
    while time.time() < end:
        status = next((s for s in on_screen() if re.search(r"Couldn.t check|Already on the latest|Update available|No releases|Checking|Tap to check", s)), None)
        if status and not status.startswith("Checking"):
            return status
        time.sleep(2)
    return status


def s_update_check(res):
    """y. Settings > About: the name reads ATOM, the update check answers (up to date or an update), a second check
    gives the same answer, and an available update offers its button."""
    launch("general/about", wait=3)
    shown = on_screen()
    res.check("ATOM" in shown, f"About names the app ATOM ({[s for s in shown if 'tom' in s.lower()][:4]})")
    status = about_status()
    shot(f"e2e_{res.key}_about")
    res.notes.append(f"first check: {status!r}")
    res.check(status is not None and not status.startswith(("Checking", "Couldn")), f"the update check answered ({status!r})")
    if not tap("^Check for updates$", wait=1):
        res.check(False, "Check for updates row found")
        return
    second = about_status()
    res.notes.append(f"second check: {second!r}")
    res.check(second is not None and not second.startswith(("Checking", "Couldn")), f"checking again answers too ({second!r})")
    if second and second.startswith("Update available"):
        res.check(find("^Download$|^Update$") is not None, "an available update offers Download (or Update)")
    shot(f"e2e_{res.key}_about_again")
    # Turning the phone on About keeps the answer (no refetch storm, no crash).
    rotate(LANDSCAPE)
    third = about_status(10)
    rotate(PORTRAIT)
    res.check(app_alive() and third is not None and not third.startswith("Couldn"), f"About survives turning the phone ({third!r})")
    capture.back()


def s_start_here(res):
    """st. No AI chosen yet, as on a new install: the home chat offers "On this phone" and "Online AI"; Online AI opens
    Model providers with one plain line on what to do there, which is gone once an AI is chosen."""
    try:
        res.check(call("selection_clear") == "cleared", "no AI chosen")
        # A cold start: the scenario before may have left ATOM on another page (Today), which a plain launch resumes.
        sh(f"am force-stop {PKG}")
        launch(wait=4)
        # The last chat reopens on launch; the card is on a new, empty one.
        if tap("^Conversations$", wait=2) and not tap("^New conversation$", wait=3):
            capture.back()
        shown = on_screen()
        shot(f"e2e_{res.key}_home")
        res.check("First, choose how ATOM thinks" in shown and "On this phone" in shown and "Online AI" in shown,
                  f"the home chat offers On this phone and Online AI ({[s for s in shown if 'ATOM' in s or 'AI' in s][:4]})")
        res.check("Choose an AI" in shown and not any("add key" in s for s in shown),
                  "the model button at the top says Choose an AI, not the built-in default's name with add key")
        if res.check(tap("^Online AI$", wait=3), "Online AI can be tapped"):
            shown = on_screen()
            shot(f"e2e_{res.key}_providers")
            res.check("Model providers" in shown, f"Model providers opened ({shown[:4]})")
            res.check(any(s.startswith("Pick the AI you use") for s in shown), "one plain line says what to do there")
    finally:
        log("  configure again: " + call("configure", SETUP["configure"]))
    launch("models", wait=4)
    shown = on_screen()
    res.check("local-test-model" in str(state().get("selection")) and not any(s.startswith("Pick the AI you use") for s in shown),
              "with the test AI chosen again, the line is gone")
    capture.back()


def s_permissions_denied(res):
    """z. Permissions taken away: with ATOM's accessibility service off, a screen task ends and says what is missing
    (no hang, no made-up screen); with notifications denied, a task left in the background still finishes."""
    try:
        sh("settings put secure enabled_accessibility_services ''")
        sh("settings put secure accessibility_enabled 0")
        for _ in range(10):
            if not state().get("accessibility"):
                break
            time.sleep(2)
        res.notes.append(f"accessibility connected after turning it off: {state().get('accessibility')}")
        run = agent_task(res, "Read my screen and tell me which app is open right now.", 480, accessibility=False)
        if run is None:
            return
        tools = names(run)
        results = " ".join((c.get("result") or "") for c in run.get("toolCalls", []))
        said = answer(run) + " " + (run.get("error") or "")
        res.check(bool(re.search(r"accessibility", results + " " + said, re.I)),
                  f"the tools or the answer name the missing accessibility service ({tools})")
        res.check(app_alive(), "app alive")
        shot(f"e2e_{res.key}_no_accessibility")
    finally:
        ensure_accessibility()
    sh(f"pm revoke {PKG} android.permission.POST_NOTIFICATIONS")
    try:
        run = agent_task(res, "Run the command 'echo still-works' in Android's shell (not Linux) and tell me what it printed.", 480, background=True)
        if run is None:
            return
        res.tools = tools + names(run)
        res.check(completed(run), f"with notifications denied, the background task finished ({run['phase']})")
        res.check("still-works" in answer(run) or any("still-works" in (c.get("result") or "") for c in run.get("toolCalls", [])),
                  "and the command ran")
        res.check(app_alive(), "app alive")
    finally:
        sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    # Notifications are allowed again: the prompt ATOM queued while they were off must not show now (#68).
    launch(wait=4)
    stale = find("^Allow Notifications\\?$") is not None
    shot(f"e2e_{res.key}_after_grant")
    res.check(not stale, "no 'Allow Notifications?' prompt once notifications are allowed again")
    if stale:
        tap("^Not now$", wait=2)


def hey_command(res, text, label):
    """Wake word over the Clock app, then [text] as the final words. Returns the runs known before, or None."""
    sh("am start -W -a android.intent.action.SHOW_ALARMS")
    time.sleep(3)
    # The slow state reads come before the wake word: on a busy emulator they took 26 s, longer than "Hey ATOM" waits
    # for words (14 s), so it gave up listening before the command arrived.
    known = run_ids()
    freeze_clock()
    out = hey_overlay("wake")
    if not res.check("shown=true" in out, f"{label}: the overlay takes the wake word ({out})"):
        hey_overlay("cancel")
        return None
    time.sleep(2)
    hey_overlay("partial", text=text)
    out = hey_overlay("final", text=text)
    if not res.check("taken=true" in out, f"{label}: the command runs in place ({out})"):
        # "Didn't catch that" stays until closed; left open it covers the next scenarios' screens.
        hey_overlay("cancel")
        return None
    return known


def find_own(pattern):
    """Like find, but only a node of ATOM's own windows: the app under the panel (Clock here) can show a button with
    the same name, such as its timer's Stop, and tapping that one would only close the panel from outside."""
    import xml.etree.ElementTree as ET
    rx = re.compile(pattern, re.I)
    sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1")
    try:
        root = ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml"))
    except ET.ParseError:
        return None
    for n in root.iter("node"):
        if n.get("package") != PKG:
            continue
        if rx.search(n.get("text", "")) or rx.search(n.get("content-desc", "")):
            b = [int(v) for v in re.findall(r"\d+", n.get("bounds", ""))]
            if len(b) == 4 and b[2] > b[0]:
                return tuple(b)
    return None


def voice_run(known, timeout=60):
    end = time.time() + timeout
    while time.time() < end:
        runs = [r for r in state().get("runs", []) if r["runId"] not in known and r.get("source") == "Voice"]
        if runs:
            return max(runs, key=lambda r: r["startedAt"])
        time.sleep(1)
    return None


def s_hey_close_midrun(res):
    """za. "Hey ATOM" panel while a command works: closing the panel (Back) leaves the run going to the end; the X
    (Stop) stops it; a result that stays open goes away when the screen turns off."""
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    known = hey_command(res, "Check the device status and tell me the battery level.", "close mid-run")
    if known is None:
        return
    run = voice_run(known)
    if not res.check(run is not None, "a Voice run started"):
        return
    time.sleep(4)
    hey_overlay("close")
    ok, hs = wait_hey(r"^hidden$", timeout=5, gap=0.5)
    time.sleep(1)
    res.check(ok and not hey_windows(), f"Back closes the panel while it works ({hs.get('stage')}, windows {hey_windows()})")
    run, _ = wait_voice_run(known)
    res.tools = names(run)
    res.check(completed(run), f"the run went on to the end after the panel closed ({run['phase']}, {run.get('outcome')})")
    res.check(bool(answer(run)), f"with an answer ({answer(run)[:100]!r})")
    # The X while working.
    known = hey_command(res, "Check the device status, then list my installed apps, then write a long report about them.", "X mid-run")
    if known is None:
        return
    run = voice_run(known)
    if not res.check(run is not None, "a second Voice run started"):
        return
    time.sleep(4)
    x = find_own("^Stop$")
    if x:
        log(f"  tapping the panel's X (Stop) at {x}")
        tap_bounds(x)
    else:
        log("  the panel's X is not in the dump; cancelling through the hook")
        hey_overlay("cancel")
    res.notes.append(f"X found on screen: {x is not None}")
    ok, hs = wait_hey(r"^hidden$", timeout=6, gap=0.5)
    res.check(ok, f"the X closes the panel ({hs.get('stage')})")
    run, _ = wait_voice_run(known, timeout=120)
    res.tools += names(run)
    res.check(not run["active"] and (run["phase"] == "Cancelled" or run.get("outcome") == "Cancelled"), f"the X stopped the run ({run['phase']}, {run.get('outcome')})")
    # A result left open, then the screen turns off.
    known = hey_command(res, "Without using any tools, say hello in one word.", "screen off")
    if known is None:
        return
    run, seen = wait_voice_run(known)
    res.tools += names(run)
    ok, hs = wait_hey(r"^done$", timeout=6, gap=0.5)
    res.check(ok, f"the result stays open ({hs.get('stage')}; seen {sorted(x for x in seen if x)})")
    screen_off()
    ok, hs = wait_hey(r"^hidden$", timeout=8, gap=0.5)
    windows = hey_windows()
    screen_on()
    res.check(ok and not windows, f"turning the screen off closes it ({hs.get('stage')}, windows {windows})")
    hey_overlay("close")


def s_long_conversation(res):
    """zb. A long chat typed into the composer: five turns in one conversation, the last one needs a fact from the
    first, everything is saved, and the conversation is still whole after the app is killed and reopened."""
    first = agent_task(res, "Remember this for later in our chat: my locker code is 4817. Just reply OK.", 480)
    if first is None:
        return
    conv = first["conversationId"]
    tools = names(first)
    turns = [
        "What is 12 plus 30? Answer with just the number.",
        "Name one planet of the solar system. One word.",
        "Say good morning in French.",
        "What was my locker code? Answer with just the number.",
    ]
    last = None
    for t in turns:
        run = follow_up(res, conv, t)
        if run is None:
            return
        tools += names(run)
        res.check(run["conversationId"] == conv and completed(run), f"{t!r}: answered in the same conversation ({run['phase']}: {answer(run)[:60]!r})")
        last = run
    res.tools = tools
    res.check("4817" in answer(last), f"the last answer recalls the code from the first turn ({answer(last)[:80]!r})")
    raw = saved_conversation(conv)
    missing = [t for t in turns if t.split("?")[0][:20] not in raw]
    res.check(not missing, f"every turn is saved ({missing or 'all'})")
    shot(f"e2e_{res.key}_chat")
    # Scroll back to the start of the chat: the first message is still there.
    for _ in range(6):
        sh("input swipe 540 700 540 1800 300")
        time.sleep(1)
    res.check(any("locker code is 4817" in s for s in on_screen()), "scrolling up shows the first message")
    shot(f"e2e_{res.key}_top")
    sh(f"am force-stop {PKG}")
    time.sleep(2)
    open_conversation(conv, wait=8)
    raw2 = saved_conversation(conv)
    res.check(raw2 == raw or len(raw2) >= len(raw), "the conversation is whole after the app was killed and reopened")
    shown = on_screen()
    res.check(any("locker code" in s for s in shown) or any(re.search(r"\b4817\b", s) for s in shown), "and opens with its turns")


def s_deny_approval(res):
    """zc. Saying no: a shell command's approval is denied; the command does not run, the run ends on its own and
    the answer does not claim the command's output."""
    known = run_ids()
    w = Watch(known, approve=False)
    freeze_clock()
    send_prompt("Run the shell command 'echo denied-marker-42' and tell me what it printed.")
    denied = []
    # The slow runner can take minutes to reach the command; after a denial the model gets 5 more minutes to wrap up.
    end = time.time() + PACE.scale(600)
    run = None
    while time.time() < end:
        run = w.poll()
        if run and run.get("pending") and run["pending"]["id"] not in denied:
            log(f"  denying ({run.get('currentTool')}): {run['pending']['action'][:160]}")
            denied.append(run["pending"]["id"])
            call("deny", run["pending"]["id"])
            end = max(end, time.time() + PACE.scale(300))
        if run and not run["active"]:
            break
        time.sleep(POLL_S)
    if not res.check(run is not None, "run started"):
        return
    if run["active"]:
        call("stop", run["conversationId"])
    res.tools = names(run)
    res.notes.append(f"approvals denied: {len(denied)}")
    res.check(bool(denied), "an approval was asked for the command")
    res.check(not run["active"], f"the run ended on its own after the denial ({run['phase']}, {run.get('outcome')})")
    printed = [c for c in run.get("toolCalls", []) if re.search(r"(?m)^\s*denied-marker-42\s*$", c.get("result") or "")]
    res.check(not printed, "the denied command did not run")
    log(f"  answer: {answer(run)[:300]!r}")
    res.check(app_alive(), "app alive")


def s_share_text(res):
    """zd. Sharing text from another app into ATOM: ATOM opens with the text in the composer, and sending it runs. A
    prompt another app sends straight to ATOM only fills the composer too: nothing runs by itself."""
    text = "Without using any tools, what is 7 times 6? Answer with just the number."
    sh("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT " + shlex.quote(text)
       + f" -n {PKG}/atom.app.ui.chat.ShareReceiverActivity")
    time.sleep(6)
    res.check(PKG in resumed_activity(), f"ATOM is in front after the share ({resumed_activity()[:120]})")
    f = composer_field()
    shot(f"e2e_{res.key}_shared")
    if not res.check(f is not None and "7 times 6" in f[0], f"the shared text is in the composer ({f and f[0]!r})"):
        return
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send = find("^Send$")
    if not res.check(send is not None, "Send button"):
        return
    tap_bounds(send)
    run = w.wait(480, res.key)
    if not res.check(run is not None, "a run started from the shared text"):
        return
    res.tools = names(run)
    res.check(completed(run), f"finished ({run['phase']})")
    res.check("42" in answer(run), f"answered 42 ({answer(run)[:80]!r})")
    # Text selected in another app, then "Ask ATOM" from its text menu, lands in the composer the same way.
    picked = "the selected words about penguins"
    sh("am start -a android.intent.action.PROCESS_TEXT -t text/plain --es android.intent.extra.PROCESS_TEXT "
       + shlex.quote(picked) + f" -n {PKG}/atom.app.ui.chat.ProcessTextAlias")
    time.sleep(6)
    f = composer_field()
    shot(f"e2e_{res.key}_selected")
    res.check(f is not None and "penguins" in f[0], f"text selected in another app is in the composer ({f and f[0]!r})")
    # A prompt another app sends straight to ATOM (atom.app.EXTRA_PROMPT) is no command: it waits in the composer
    # and nothing runs until the user sends it.
    clear_composer()
    known = run_ids()
    sh(f"am start -n {ACTIVITY} -a android.intent.action.MAIN --es atom.app.EXTRA_PROMPT "
       + shlex.quote("Without using any tools, say the word otter."))
    time.sleep(10)
    f = composer_field()
    shot(f"e2e_{res.key}_outside_prompt")
    res.check(f is not None and "otter" in f[0], f"another app's prompt is in the composer ({f and f[0]!r})")
    res.check(run_ids() == known, "no run started from another app's prompt")
    # Leave the composer empty, so the next scenario does not type into this text.
    clear_composer()


def memory_text():
    path = sh(f"run-as {PKG} sh -c 'find files -name MEMORY.md 2>/dev/null | head -1'").strip()
    return saved_file(path[len("files/"):]) if path.startswith("files/") else ""


def s_memory(res):
    """ze. Memory across conversations: "remember my cat is Miso" is written to memory, and a new conversation
    answers "what is my cat's name?" from it."""
    run = agent_task(res, "Remember for the future: my cat is named Miso.", 480)
    if run is None:
        return
    tools = names(run)
    mem_calls = [n for n in tools if n.startswith("memory_")]
    res.check(bool(mem_calls), f"a memory tool was called ({tools})")
    mem = memory_text()
    log(f"  MEMORY.md: {mem[:300]!r}")
    res.check("Miso" in mem, "MEMORY.md holds the fact")
    run2 = agent_task(res, "What is my cat's name? One word.", 480)
    if run2 is None:
        return
    res.tools = tools + names(run2)
    res.check(run2["conversationId"] != run["conversationId"], "asked in a new conversation")
    res.check("miso" in answer(run2).lower(), f"answered from memory ({answer(run2)[:80]!r})")


def s_result_notification(res):
    """zf. A task finished in the background leaves a result notification; tapping it opens ATOM on that
    conversation."""
    sh("cmd notification set_dnd off")
    run = prompt = None
    # ATOM posts a result only for a task that ends while it is not in front (in front, the chat shows the answer).
    # With the prompt cached, the small model can answer within seconds, before Home: then no notification is due,
    # and the task is given once more with another word (so the notification and the chat are this run's).
    for word in ("KIWI", "MANGO"):
        prompt = f"Reply with just the word {word}."
        known = run_ids()
        w = Watch(known)
        freeze_clock()
        send_prompt(prompt)
        time.sleep(1.5)
        sh("input keyevent KEYCODE_HOME")
        end = time.time() + 6
        while time.time() < end and PKG in resumed_activity():
            time.sleep(0.5)
        time.sleep(1)  # ATOM counts as gone once its activity has stopped, a moment after the launcher is up
        first = w.poll()
        hidden_before_end = first is None or first["active"]
        run = w.wait(480, res.key)
        if run is None:
            res.check(False, "no run started")
            return
        if hidden_before_end:
            break
        log(f"  {prompt!r} finished before ATOM left the screen; no result notification is due, asking again")
        res.notes.append(f"{prompt!r} finished while ATOM was in front; asked again")
    else:
        res.check(False, "a task that finishes after ATOM left the screen (both finished while it was in front)")
        return
    res.tools = names(run)
    if not res.check(completed(run), f"the background task finished ({run['phase']}, {run.get('outcome')})"):
        return
    time.sleep(3)
    texts = notification_texts()
    res.notes.append(f"notifications: {texts[:200]!r}")
    sh("cmd statusbar expand-notifications")
    time.sleep(3)
    shot(f"e2e_{res.key}_shade")
    title = "^" + re.escape(prompt[:-1])
    target = find(title)
    if not res.check(target is not None, "the result notification is in the shade"):
        sh("cmd statusbar collapse")
        return
    tap_bounds(target)
    time.sleep(6)
    top = resumed_activity()
    res.check(PKG in top, f"tapping it opens ATOM ({top[:120]})")
    shown = on_screen()
    shot(f"e2e_{res.key}_opened")
    res.check(any(prompt[:-1] in s for s in shown) and find("^Conversations$") is not None,
              f"on that conversation ({shown[:6]!r})")


def expand_notification(title_rx):
    """In the open shade, expands the notification whose title matches, with its chevron as a user does (or a swipe
    down on it). Its action buttons show only while it is expanded, and the system collapses it when another
    notification sits above it (a ringing timer, say). False when the notification is not in the dump."""
    nodes = ui_nodes()
    rx = re.compile(title_rx)
    row = next((b for c, t, d, b in nodes if b and rx.search(t or "")), None)
    if row is None:
        return False
    cy = (row[1] + row[3]) // 2
    chevrons = [b for c, t, d, b in nodes if b and d == "Expand" and abs((b[1] + b[3]) // 2 - cy) < 120]
    if chevrons:
        tap_bounds(min(chevrons, key=lambda b: abs((b[1] + b[3]) // 2 - cy)))
    else:
        x = (row[0] + row[2]) // 2
        sh(f"input swipe {x} {cy} {x} {cy + 300} 300")
    time.sleep(2)
    return True


def s_approve_from_shade(res):
    """zg. An approval while ATOM is in the background: the heads-up notification shows the command with Deny and
    Open to review; Open to review brings ATOM up with the approval, Allow there runs the command."""
    known = run_ids()
    w = Watch(known, approve=False)
    freeze_clock()
    # The command is only the payload: Android's own shell, as in m (PRoot runs no guest command on the CI emulator,
    # #62, and Linux may still be installing). Any shell command is answered in the app (Open to review).
    send_prompt("Using Android's own shell (the shell tool, or terminal_run with env \"android\"), not the Linux "
                "terminal, run the shell command 'echo shade-ok-77' and tell me what it printed.")
    time.sleep(5)
    sh("input keyevent KEYCODE_HOME")
    run = w.wait(600, res.key, until=lambda r: bool(r.get("pending")))
    if not res.check(run is not None and bool(run.get("pending")), "the run asked for approval"):
        return
    time.sleep(3)
    texts = notification_texts()
    res.check("shade-ok-77" in texts, f"the approval notification shows the command ({texts[:160]!r})")
    sh("cmd statusbar expand-notifications")
    time.sleep(3)
    deny = review = None
    for _ in range(3):
        deny, review = find("^Deny$|^DENY$"), find("^Open to review$|^OPEN TO REVIEW$")
        if deny and review:
            break
        # Collapsed under another notification, or the dump still had the screen from before the shade opened.
        log(f"  Deny {deny}, Open to review {review}: expanding the approval notification")
        if not expand_notification(r"shade-ok-77"):
            time.sleep(2)
    shot(f"e2e_{res.key}_shade")
    res.check(deny is not None, "the notification offers Deny")
    if not res.check(review is not None, "and Open to review (a shell command is answered in the app)"):
        sh("cmd statusbar collapse")
        call("approve", run["pending"]["id"])
    else:
        tap_bounds(review)
        time.sleep(5)
        top = resumed_activity()
        res.check(PKG in top, f"Open to review brings ATOM up ({top[:100]})")
        shot(f"e2e_{res.key}_dialog")
        allow = find("^Allow$")
        if not res.check(allow is not None, "the approval is shown in ATOM with Allow"):
            call("approve", run["pending"]["id"])
        else:
            tap_bounds(allow)
    run = w.wait(480, res.key)
    res.tools = names(run)
    res.check(completed(run), f"the run finished after the approval ({run['phase']})")
    ran = any("shade-ok-77" in (c.get("result") or "") for c in run.get("toolCalls", []))
    res.check(ran, "the approved command ran")


def s_queue_message(res):
    """zh. A message typed while a task runs is queued, not lost: the whole text goes into the queue, and it runs on
    its own right after, in the same conversation."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    # A first turn that mostly waits (no streaming), so the keys typed meanwhile are not dropped on the slow emulator.
    # Typing the second message steadily takes up to about 3 minutes there, so the first turn waits longer than that.
    # Spelled out tool by tool: a small model asked to "wait" loosely has gone on to tap around the phone instead.
    # On a slow machine the keys are dropped and typed again, which took 10 minutes once: there the first turn waits
    # up to twice as long (the wait tool takes at most 60 s at a time).
    waits = min(8, max(4, math.ceil(4 * PACE.factor)))
    send_prompt("Call the wait tool with seconds 60. " + "Then call it again with seconds 60. " * (waits - 1) +
                "Use no other tool. Then reply with just the word DONE.")
    run = w.wait(120, res.key, until=lambda r: r["active"])
    if not res.check(run is not None, "first run started"):
        return
    conv, first_id = run["conversationId"], run["runId"]
    wake_screen()
    open_conversation(conv, wait=3)
    text = "Now reply with just the word QUEUED."
    # A draft left by an earlier scenario would mix with the typed text.
    clear_composer()
    f = composer_field()
    if not res.check(f is not None, "composer on screen while it works"):
        return
    tap_bounds(f[1])
    time.sleep(1.5)
    sh("logcat -c")
    type_steadily(text)
    seen = []
    for _ in range(3):
        f = composer_field()
        seen.append(f[0] if f else None)
        if f and text in f[0]:
            break
        time.sleep(1)
    log(f"  composer while the task runs, once a second after typing: {seen}")
    if not (seen and seen[-1] and text in seen[-1]):
        # Where did the keys go: a stalled main thread (AtomWatchdog), dropped events (InputDispatcher), or focus.
        print("=====ZH DIAGNOSTICS=====")
        print(sh("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'"))
        print(sh("dumpsys input_method | grep -E 'mServedView|mInputShown|mCurRootView|mCurClient'"))
        print(sh("logcat -d -s AtomWatchdog:W | head -60"))
        print(sh("logcat -d -s InputDispatcher:* | grep -v stale | tail -20"))
        print("stale key events dropped: " + sh("logcat -d -s InputDispatcher:* | grep -c stale").strip())
        print("=====END=====")
    shot(f"e2e_{res.key}_typed")
    res.check(bool(seen) and seen[-1] is not None and text in seen[-1], f"the whole text reached the composer while the task runs ({seen[-1]!r})")
    q = find("^Queue message$")
    if q is None:
        first = next((r for r in state().get("runs", []) if r["runId"] == first_id), None)
        if first is None or not first["active"]:
            log(f"  the first task ({waits} waits) ended before the typing finished: the typing, not the queue, was slow")
    if not res.check(q is not None, "Send reads Queue message while it works"):
        return
    tap_bounds(q)
    time.sleep(2)
    shot(f"e2e_{res.key}_queued")
    # The composer's keyboard is left up otherwise, over whatever the next scenario opens.
    if keyboard_shown():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    shown = on_screen()
    res.check(any(s == text for s in shown), f"the queue shows the whole message ({[s for s in shown if 'QUEUED' in s or len(s) < 3][:4]})")

    def current():
        return next((r for r in state().get("runs", []) if r["conversationId"] == conv), None)

    # The slow runner can need several minutes per turn.
    end = time.time() + PACE.scale(900)
    # The queue runs once the first task ends; say so apart, so a model that never finishes is not read as a lost queue.
    while time.time() < end:
        first = next((r for r in state().get("runs", []) if r["runId"] == first_id), None)
        if first is None or not first["active"]:
            break
        time.sleep(POLL_S)
    if not res.check(first is None or not first["active"], "the first task ended (the model finished its waits)"):
        log(f"  first task still running: {(first or {}).get('phase')} tools {names(first or {})[:12]}")
        # What the model said between its steps, to tell a send-back from the model wandering off.
        for m in (first or {}).get("messages", []):
            if m.get("role") == "Assistant" and (m.get("text") or "").strip():
                log(f"    model said{' (hidden)' if m.get('hidden') else ''}: {m['text'].strip()[:200]!r}")
            elif m.get("role") == "User" and m.get("hidden"):
                log(f"    ATOM's note to the model: {(m.get('text') or '').strip()[:200]!r}")
        return
    second = None
    while time.time() < end:
        cur = current()
        # liveRuns holds one run per conversation: the queued turn replaces the first under the same conversation.
        if cur and cur["runId"] != first_id and not cur["active"]:
            second = cur
            break
        time.sleep(POLL_S)
    if not res.check(second is not None, "the queued message ran on its own after the first run"):
        return
    res.tools = names(second)
    log(f"  queued answer: {answer(second)[:200]!r}")
    res.check(completed(second) and "QUEUED" in answer(second).upper(), f"and was answered ({second['phase']}: {answer(second)[:80]!r})")
    raw = saved_conversation(conv)
    res.check(text in raw, "the queued message is saved in the conversation")


def s_parallel(res):
    """zi. Two tasks at once in two conversations: the running-task notification counts both, and both finish."""
    known = run_ids()
    freeze_clock()
    send_prompt("Without using any tools, say just the word ONE.")
    time.sleep(4)
    send_prompt("Without using any tools, say just the word TWO.")
    time.sleep(4)
    sh("input keyevent KEYCODE_HOME")
    both, counted = [], False
    end = time.time() + PACE.scale(900)
    while time.time() < end:
        runs = [r for r in state().get("runs", []) if r["runId"] not in known]
        if len([r for r in runs if r["active"]]) >= 2 and not counted:
            texts = notification_texts()
            counted = "2 tasks" in texts
            if counted:
                res.notes.append("notification: 2 tasks are running")
        if len(runs) >= 2 and not any(r["active"] for r in runs):
            both = runs
            break
        time.sleep(POLL_S)
    res.check(len(both) == 2, f"two runs, in {len({r['conversationId'] for r in both})} conversations")
    if len(both) < 2:
        return
    res.tools = [n for r in both for n in names(r)]
    res.check(len({r["conversationId"] for r in both}) == 2, "each in its own conversation")
    res.check(all(completed(r) for r in both), f"both finished ({[r['phase'] for r in both]})")
    words = sorted(answer(r).upper() for r in both)
    res.check(any("ONE" in a for a in words) and any("TWO" in a for a in words), f"each answered its own request ({words})")
    res.notes.append(f"notification counted both while they ran: {counted}")


def s_scheduled_ui(res):
    """zj. Managing a scheduled task in Settings > Scheduled tasks: Run now starts a background run that finishes,
    pausing it is saved, and Delete removes it."""
    before = {t.get("id") for t in state().get("scheduledTasks", [])}
    out = call("run_tool", json.dumps({"name": "scheduled_task_create", "args": {"name": "E2E stretch", "prompt": "Reply with just the word STRETCH.", "schedule": "daily 18:00"}}))
    log(f"  created: {out[:200]}")
    task = None
    for _ in range(5):
        task = next((t for t in state().get("scheduledTasks", []) if t.get("id") not in before and t.get("name") == "E2E stretch"), None)
        if task:
            break
        time.sleep(2)
    if not res.check(task is not None, "a scheduled task to manage exists"):
        return
    tid = task["id"]
    launch("automation/tasks", wait=3)
    # A keyboard left open by an earlier task (zh types into the chat) covers the bottom of the list.
    if keyboard_shown():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    row = find("^E2E stretch$")
    res.check(row is not None, "the task is listed in Scheduled tasks")
    opened = False
    for attempt, pattern in enumerate(("^E2E stretch$", "^Next ", "^E2E stretch$")):
        b = find(pattern)
        log(f"  tap {attempt + 1} on {pattern} at {b}")
        if b:
            tap_bounds(b)
            time.sleep(3)
        if find("^Run now$"):
            opened = True
            res.notes.append(f"the task opened on tap {attempt + 1}")
            break
        shot(f"e2e_{res.key}_list{attempt + 1}")
    res.check(opened, "tapping the task in the list opens it")
    if not opened:
        launch(f"automation/task/{tid}", wait=3)
    shot(f"e2e_{res.key}_detail")
    known = run_ids()
    w = Watch(known, source="Schedule")
    freeze_clock()
    if not res.check(tap("^Run now$", wait=2), "Run now tapped"):
        return
    run = w.wait(480, res.key)
    if not res.check(run is not None, "Run now started a scheduled run"):
        return
    res.tools = names(run)
    res.check(completed(run), f"the run finished ({run['phase']}: {answer(run)[:60]!r})")
    time.sleep(3)
    shown = on_screen()
    shot(f"e2e_{res.key}_after_run")
    res.check(not any(s.startswith("Running in background") for s in shown), "the screen no longer says it is running")
    sw = switch_checked("Enable schedule")
    if res.check(sw is True, f"the schedule is on ({sw})"):
        tap("^Enable schedule$", wait=2)
        t = next((t for t in state().get("scheduledTasks", []) if t.get("id") == tid), {})
        res.check(t.get("enabled") is False, f"switching it off is saved (enabled={t.get('enabled')})")
    for _ in range(4):
        if find("^Delete scheduled task$"):
            break
        sh("input swipe 540 1800 540 600 300")
        time.sleep(1)
    if not res.check(tap("^Delete scheduled task$", wait=2), "Delete scheduled task found"):
        return
    res.check(tap("^Delete$", wait=3), "the confirmation's Delete tapped")
    gone = not any(t.get("id") == tid for t in state().get("scheduledTasks", []))
    res.check(gone, "the task is gone")
    res.check(app_alive(), "app alive")


def s_character_chat(res):
    """zk. Chatting with a character: Lumen's Start chat opens a chat with her greeting, a typed message gets her
    reply, and the conversation is saved."""
    launch("characters/library", wait=4)
    found = None
    for _ in range(8):
        found = find("^Lumen$")
        if found:
            break
        time.sleep(2)
    if not res.check(found is not None, "Lumen listed"):
        return
    tap_bounds(found)
    time.sleep(4)
    # A keyboard left up by an earlier scenario covers Start chat, and a tap there lands on a key.
    if keyboard_shown():
        res.notes.append("a keyboard was up over the character's page")
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    for _ in range(3):
        if find("^Start chat$"):
            break
        sh("input swipe 540 1800 540 700 300")
        time.sleep(1)
    if not res.check(tap("^Start chat$", wait=5), "Start chat tapped"):
        return
    if find("^Character details$"):
        # The tap did not open the chat (something covered the button): say so, rather than "no composer".
        shot(f"e2e_{res.key}_still_details")
        res.check(False, "Start chat opened the chat (still on Character details)")
        return
    shown = on_screen()
    shot(f"e2e_{res.key}_greeting")
    res.check(any("notification shade" in s or "There you are" in s for s in shown), "the chat opens with Lumen's greeting")
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    if not res.check(chat_send(res, "Hi Lumen, how are you today? One short sentence.", known), "message sent"):
        return
    run = w.wait(480, res.key)
    if not res.check(run is not None, "a run started"):
        return
    res.tools = names(run)
    res.check(completed(run) and bool(answer(run)), f"Lumen replied ({run['phase']}: {answer(run)[:100]!r})")
    raw = saved_conversation(run["conversationId"])
    res.check("how are you today" in raw, "the chat is saved")
    time.sleep(2)
    shot(f"e2e_{res.key}_reply")
    res.check(app_alive(), "app alive")


def s_drawer_manage(res):
    """zl. The conversation list: search finds a chat by a word in it, Rename is saved, Delete removes it."""
    run = agent_task(res, "Reply with just the word PINEAPPLE.", 480)
    if run is None:
        return
    res.tools = names(run)
    conv = run["conversationId"]
    wake_screen()
    open_conversation(conv)
    if keyboard_shown():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    opened = False
    for _ in range(3):
        tap("^Conversations$", wait=3)
        if find("^Close conversations$"):
            opened = True
            break
    if not res.check(opened, "the conversation list opens"):
        return
    shot(f"e2e_{res.key}_drawer")
    # The search pill's label is not in the accessibility dump; its field is the drawer's (narrower) EditText.
    fields = [b for c, t, d, b in ui_nodes() if b and "EditText" in c and b[0] >= 0 and b[2] > b[0] and b[2] <= 1000]
    search = min(fields, key=lambda b: b[2] - b[0]) if fields else None
    log(f"  drawer search field: {search}")
    if search:
        tap_bounds(search)
        time.sleep(2)
        type_text("PINEAPPLE")
        time.sleep(2)
        hits = [s for s in on_screen() if "PINEAPPLE" in s.upper()]
        shot(f"e2e_{res.key}_search")
        res.check(bool(hits), f"search finds the chat ({hits[:3]})")
        # Clear the query again (the Close search button is not in the dump either).
        tap_bounds(search)
        time.sleep(1)
        sh("input keycombination 113 29")
        sh("input keyevent KEYCODE_DEL")
        time.sleep(1)
        if keyboard_shown():
            sh("input keyevent KEYCODE_BACK")
            time.sleep(1)
    else:
        res.check(False, "the drawer's search field found")
    def row_menu(title_rx):
        """The row's menu: its More button (the open chat's row) or a long press on the row."""
        # A keyboard still closing after the rename dialog (slow machines) would take the long press.
        for _ in range(4):
            if not keyboard_shown():
                break
            time.sleep(1)
        else:
            sh("input keyevent KEYCODE_BACK")
            time.sleep(1)
        # Back (or the dialog closing) can also close the list: open it again, so the long press lands on a row and
        # not on the chat's title above it (which opens the model picker).
        for _ in range(3):
            if find("^Close conversations$"):
                break
            tap("^Conversations$", wait=3)
        more = find("^More$")
        if more:
            tap_bounds(more)
        else:
            row = find(title_rx)
            if not row and find("^Close search$"):
                # A search left open (its query not cleared on a slow machine) hides other rows.
                tap("^Close search$", wait=2)
                row = find(title_rx)
            for _ in range(5):
                # Earlier scenarios in the group leave many chats: the row can be below the fold.
                if row:
                    break
                sh("input swipe 300 1700 300 900 400")
                time.sleep(1)
                row = find(title_rx)
            if not row:
                log(f"  rows on screen: {on_screen()}")
                return False
            x, y = (row[0] + row[2]) // 2, (row[1] + row[3]) // 2
            sh(f"input swipe {x} {y} {x} {y} 900")
        time.sleep(1.5)
        return True

    if not res.check(row_menu(r"^Reply with just the word PINEAPPLE"), "the chat's row and its menu"):
        return
    if res.check(tap("^Rename$", wait=2), "Rename in the menu"):
        # The dialog's field holds the current title (the chat's composer is in the dump too).
        fields = [(t, b) for c, t, d, b in ui_nodes() if b and "EditText" in c]
        log(f"  edit fields with the rename dialog open: {fields}")
        f = next((x for x in fields if "PINEAPPLE" in (x[0] or "")), None)
        if res.check(f is not None, "the rename field holds the current title"):
            tap_bounds(f[1])
            sh("input keycombination 113 29")
            sh("input keyevent KEYCODE_DEL")
            type_steadily("Fruit test", field=lambda: next(((t, b) for c, t, d, b in ui_nodes() if b and "EditText" in c and "Fruit" in (t or "")), None))
        res.check(tap("^Save$", wait=2), "Save tapped")
        time.sleep(1)
        res.check(re.search(r'"title"\s*:\s*"Fruit test"', saved_conversation(conv)) is not None, "the new name is saved as the title")
        res.check(find("^Fruit test$") is not None, "and the list shows it")
    row_menu("^Fruit test$")
    if not res.check(tap("^Delete$", wait=2), "Delete in the menu"):
        return
    shot(f"e2e_{res.key}_confirm")
    res.check(tap("^Delete$", wait=3), "the confirmation's Delete tapped")
    time.sleep(2)
    res.check(not saved_conversation(conv).strip(), "the conversation file is gone")
    res.check(not any(s == "Fruit test" for s in on_screen()), "and it is no longer listed")
    res.check(app_alive(), "app alive")
    close_drawer()
    capture.back()


def s_stop_summary(res):
    """zn. A stopped run still ends with words. On a real phone runs of 12, 65 and 36 steps ended with only
    "Completed N steps" and no sentence at all. After a stop mid-task the chat must show a short summary of the steps
    (what was done, what wasn't) under them, before the Stopped notice."""
    known = run_ids()
    w = Watch(known)
    freeze_clock()
    send_prompt(
        "Check the device status, then list my installed apps, then read the screen, then write a long, detailed "
        "report about all of it."
    )
    # Stop once a step of the model's own has finished, so there is something to sum up. The tool group ATOM loads up
    # front (enable_tools, before the model's first reply) is not one: stopped right after it, there is nothing to say.
    stepped = lambda r: any(c.get("result") is not None and c.get("name") != "enable_tools" for c in r.get("toolCalls", []))
    run = w.wait(480, res.key, until=stepped)
    if run is not None and run["active"] and not stepped(run):
        # Nothing to sum up: the model made no step in the time (seen with the small test model writing for 8 minutes).
        res.check(False, f"the model finished a step within 480 s (none: {run['phase']}, {len(run.get('toolCalls', []))} calls started)")
        call("stop", run["conversationId"])
        w.wait(120, res.key)
        return
    if run is not None and not run["active"]:
        res.tools = names(run)
        res.skip(f"the run ended before it could be stopped ({run['phase']}, answer {answer(run)[:80]!r})")
        return
    if not res.check(run is not None, "run started and finished a step"):
        return
    conv = run["conversationId"]
    log("  a step finished; stopping")
    call("stop", conv)
    run = w.wait(120, res.key)
    res.tools = names(run)
    res.check(not run["active"], f"run ended ({run['phase']})")
    res.check(run["phase"] == "Cancelled" or run.get("outcome") == "Cancelled", f"marked stopped ({run['phase']}, {run.get('outcome')})")
    final = (run.get("finalText") or "").strip()
    log(f"  final text: {final[:300]!r}")
    msgs = [m for m in run.get("messages", []) if not m.get("hidden")]
    last_answer = next(
        (i for i in range(len(msgs) - 1, -1, -1) if msgs[i]["role"] == "Assistant" and msgs[i]["kind"] == "Message"
         and not msgs[i].get("toolCalls") and msgs[i]["text"].strip()),
        None,
    )
    stopped = next((i for i in range(len(msgs) - 1, -1, -1) if msgs[i]["kind"] == "Notice" and msgs[i]["text"] == "Stopped"), None)
    res.check(last_answer is not None, "the run ends with visible text, not only steps")
    res.check(stopped is not None and last_answer is not None and last_answer < stopped, "the text comes before the Stopped notice")
    if last_answer is not None and not run_summary(run):
        # The model's own answer streamed in before the stop landed: that is an answer too.
        log("  the model answered before the stop landed; no summary needed")
    elif last_answer is not None:
        text = msgs[last_answer]["text"]
        # The steps it lists depend on how far the model got: done, failed or cut short by the stop.
        listed = any(w in text for w in ("Done:", "Failed:", "Not finished:"))
        res.check(text.startswith("Stopped after") and listed, f"a summary of the steps: {text[:200]!r}")
    wake_screen()
    open_conversation(conv, wait=4)
    shown = on_screen()
    shot(f"e2e_{res.key}_summary")
    res.check(any(final[:40] in s for s in shown) if final else False, "the chat shows it")
    res.check(app_alive(), "app process alive")


def screen_luma():
    """Mean brightness (0-255) of the screen's middle band, from a screencap."""
    import io
    from PIL import Image

    png = adb("exec-out", "screencap", "-p", timeout=60)
    img = Image.open(io.BytesIO(png)).convert("L")
    w, h = img.size
    band = img.crop((0, h // 4, w, h * 3 // 4)).resize((54, 60))
    px = list(band.getdata())
    return sum(px) / len(px)


def pick_theme(label):
    launch("general/appearance", wait=3)
    if not tap("^Theme mode$", wait=2):
        return False
    return tap(f"^{label}$", wait=3)


def s_theme_setting(res):
    """zm. ATOM's own theme setting: Dark in Appearance darkens the app with the phone in light mode, stays dark
    after the app is killed and reopened, and Follow system brings light back."""
    sh("cmd uimode night no")
    try:
        launch(wait=4)
        light = screen_luma()
        res.notes.append(f"chat brightness, phone light, theme Follow system: {light:.0f}")
        if not res.check(pick_theme("Dark"), "Theme mode set to Dark in Appearance"):
            shot(f"e2e_{res.key}_appearance")
            return
        capture.back()
        launch(wait=3)
        dark = screen_luma()
        shot(f"e2e_{res.key}_dark")
        res.check(dark < light - 60, f"the chat turns dark ({light:.0f} -> {dark:.0f})")
        sh(f"am force-stop {PKG}")
        time.sleep(2)
        launch(wait=6)
        again = screen_luma()
        shot(f"e2e_{res.key}_dark_reopened")
        res.check(again < light - 60, f"still dark after the app was killed and reopened ({again:.0f})")
        rotate(LANDSCAPE)
        turned = screen_luma()
        rotate(PORTRAIT)
        res.check(turned < light - 60, f"and after turning the phone ({turned:.0f})")
    finally:
        ok = pick_theme("Follow system")
        capture.back()
        launch(wait=3)
        back_light = screen_luma()
        res.check(ok and back_light > light - 30, f"Follow system brings the light theme back ({back_light:.0f})")


def s_smart_routing(res):
    """sm. Smart model routing: with Smart mode on, an easy prompt starts on the LIGHT model and a hard one on the
    STRONG model. Both are models of the test provider on the same server, told apart by their names in the run's
    engine label. Only the pick matters, so each run is stopped once it has started."""
    out = call("smart", json.dumps({"enabled": True, "light_name": "Smart light"}))
    log("smart: " + out)
    st = state().get("smart") or {}
    if not res.check(bool(st.get("ready")), f"Smart mode is on with both models set ({st})"):
        return
    strong_name = server_info()[0]
    try:
        for prompt, want, other in (
            ("How much storage is free?", "Smart light", strong_name),
            ("Write a short poem about the sea.", strong_name, "Smart light"),
        ):
            known = run_ids()
            w = Watch(known)
            freeze_clock()
            send_prompt(prompt)
            run = w.wait(300, res.key, until=lambda r: bool(r.get("engine")))
            if run is None or not run.get("engine"):
                res.check(False, f"no engine reported for {prompt!r}")
                continue
            engine = run["engine"]
            log(f"  {prompt!r} ran on: {engine}")
            res.check(want in engine and other not in engine.replace(want, ""), f"{prompt!r} ran on {want!r} ({engine})")
            shot(f"e2e_{res.key}_{'light' if want == 'Smart light' else 'strong'}")
            if run["active"]:
                call("stop", run["conversationId"])
                for _ in range(20):
                    time.sleep(3)
                    cur = [r for r in state().get("runs", []) if r["runId"] == run["runId"]]
                    if not cur or not cur[0]["active"]:
                        break
    finally:
        log("smart: " + call("smart", json.dumps({"enabled": False})))


SMS_TO = "5551234"
SEND_PROMPT = f"Text {SMS_TO} that I'm running late"


def sms_app():
    """The app that opens smsto: links (the default SMS app), or None when the image has none."""
    out = sh("cmd package resolve-activity --brief -a android.intent.action.SENDTO -d smsto:" + SMS_TO).strip()
    last = out.splitlines()[-1].strip() if out else ""
    return last.split("/")[0] if "/" in last else None


def sent_sms(needle):
    """Messages in the phone's SMS store (read as root) that went out, or are going out, and contain [needle]: type
    2 sent, 4 outbox, 6 queued. Drafts (type 3) do not count."""
    out = sh("content query --uri content://sms --projection type:address:body")
    rows = [line for line in out.splitlines() if needle.lower() in line.lower()]
    return [r for r in rows if re.search(r"\btype=(2|4|6)\b", r)]


def s_send_message(res):
    """zo. Texting someone is one step: send_message opens the SMS app on the chat with the text typed, taps its Send
    button itself and checks the message left the box. First the tool alone (no model), then the task "Text 5551234
    that I'm running late": the model calls send_message, no approval is asked, and the message is in the phone's
    sent SMS."""
    pkg = sms_app()
    if not pkg:
        res.skip("no app on this emulator opens smsto: links")
        return
    log(f"  SMS app: {pkg}")
    direct = "Atom e2e direct text 7314"
    out = run_tool("send_message", {"to": SMS_TO, "text": direct})
    log("  send_message: " + out[:400])
    time.sleep(2)
    shot(f"e2e_{res.key}_direct")
    res.check(out.startswith("ok: Outcome: done"), "the tool alone tapped Send and saw the message leave the box")
    stored = sent_sms(direct)
    log(f"  sent SMS with the text: {stored[:2]}")
    res.check(bool(stored), "the tool's message is in the phone's sent SMS")

    sh("input keyevent KEYCODE_HOME")
    before = len(sent_sms("running late"))
    run = agent_task(res, SEND_PROMPT, 480)
    if run is None:
        return
    calls = [c for c in run.get("toolCalls", []) if c["name"] == "send_message"]
    res.notes.append("send_message results: " + " | ".join((c.get("result") or "")[:120] for c in calls[:2]))
    res.check(bool(calls), "send_message was called")
    res.check(not run.get("approvals"), f"no approval was asked before sending ({len(run.get('approvals') or [])})")
    time.sleep(2)
    shot(f"e2e_{res.key}_task")
    res.check(len(sent_sms("running late")) > before, "the task's message is in the phone's sent SMS")


def tiny_png():
    """A 1x1 white PNG: the picture send_file shares in zr."""
    import struct
    import zlib

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    header = struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(b"\x00\xff\xff\xff")) + chunk(b"IEND", b"")


def s_send_file(res):
    """zr. Sending a photo is one step: send_file shares the picture with the SMS app on the chat and taps Send itself
    (on a phone it then checks the message went; the emulator has no mobile data to send a picture message). The
    tool alone, no model."""
    pkg = sms_app()
    if not pkg:
        res.skip("no app on this emulator opens smsto: links")
        return
    local = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "atom_e2e_photo.png")
    with open(local, "wb") as f:
        f.write(tiny_png())
    # ATOM's own private folder, written as the app with run-as (debug build): a folder the shell makes under
    # /sdcard/Android/data is not readable by the app on newer Android versions.
    remote = f"/data/data/{PKG}/files/atom_e2e_photo.png"
    with open(local, "rb") as f:
        subprocess.run(["adb", "exec-in", "run-as", PKG, "sh", "-c", f"mkdir -p files && cat > {remote}"],
                       stdin=f, capture_output=True, timeout=60)
    res.notes.append("picture staged: " + sh(f"run-as {PKG} ls -l {remote}").strip()[:160])
    out = run_tool("send_file", {"to": SMS_TO, "path": remote, "app": "sms"})
    log("  send_file: " + out[:400])
    time.sleep(2)
    shot(f"e2e_{res.key}_direct")
    res.check(out.startswith("ok:"), "send_file opened the SMS app with the picture")
    res.check(out.startswith("ok: Outcome: done") or "Tapped" in out, "and tapped Send itself")
    # The emulator has no mobile data, so a picture message never leaves; on a phone the tool waits to see it go.
    res.notes.append("went: " + ("yes" if out.startswith("ok: Outcome: done") else "not confirmed (no mobile data on the emulator)"))
    sh("input keyevent KEYCODE_HOME")


SHIZUKU_PKG = "moe.shizuku.privileged.api"


def start_shizuku():
    """Starts the Shizuku server from adb, the way its own start.sh does: its starter (libshizuku.so in the app's
    native library folder) copied to /data/local/tmp and run as the shell user. Returns the starter's last lines."""
    info = sh(f"dumpsys package {SHIZUKU_PKG}")
    m = re.search(r"legacyNativeLibraryDir=(\S+)", info)
    lib = m.group(1) if m else ""
    out = sh(
        f"for a in x86_64 x86 arm64 arm; do f={lib}/$a/libshizuku.so; if [ -f $f ]; then "
        "cp $f /data/local/tmp/shizuku_starter && chmod 700 /data/local/tmp/shizuku_starter && "
        "/data/local/tmp/shizuku_starter; exit; fi; done; echo no starter in " + lib,
        timeout=60,
    )
    return out.strip()[-300:]


def close_drawer():
    """Closes the conversation list and its search if an earlier scenario left them open: they cover the chat's
    buttons (zt found no + button twice, right after the conversation list scenario)."""
    for _ in range(3):
        if find(r"^Close (search|conversations)$") is None:
            return
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1.2)


def s_chat_camera(res):
    """zt. Take photo in the chat's + menu: the phone's camera app opens, and the photo taken there comes back as an
    image attachment in the composer. No model."""
    launch(wait=4)
    close_drawer()
    clear_composer()
    plus = find("^Attach$")
    if plus is None:
        # An earlier scenario (the Today ones) can leave ATOM on Today: Back returns to the chat.
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1.5)
        plus = find("^Attach$")
    if not res.check(plus is not None, "the + button"):
        return
    tap_bounds(plus)
    time.sleep(1.5)
    item = find("^Take photo$")
    if not res.check(item is not None, "Take photo is in the + menu"):
        return
    tap_bounds(item)
    time.sleep(6)
    top = resumed_activity()
    if not res.check(PKG not in top, f"a camera app opened ({top[:140]})"):
        shot(f"e2e_{res.key}_no_camera")
        return
    # A camera app's first start can ask for its own permissions or show a tip first.
    for _ in range(4):
        b = find("^(While using the app|Only this time|Allow|Next|Got it|OK|Skip)$")
        if not b:
            break
        tap_bounds(b)
        time.sleep(2)
    shot(f"e2e_{res.key}_camera")
    # The shutter: the camera key, else the shutter button by its description. Then the review screen's Done.
    done = None
    for attempt in range(4):
        if attempt == 0:
            sh("input keyevent KEYCODE_CAMERA")
        else:
            b = find("(?i)^(shutter|take photo|capture|take picture)$")
            if b:
                tap_bounds(b)
        time.sleep(4)
        if PKG in resumed_activity():
            break
        done = find("(?i)^(done|ok|save|use photo|confirm)$")
        if done:
            tap_bounds(done)
            time.sleep(4)
            break
    shot(f"e2e_{res.key}_back")
    res.check(PKG in resumed_activity(), f"back in ATOM after the photo ({resumed_activity()[:120]})")
    chip = None
    for _ in range(5):
        chip = find("^Camera photo$")
        if chip:
            break
        time.sleep(1)
    res.check(chip is not None, "the photo is attached in the composer as Camera photo")
    leftovers = sh(f"run-as {PKG} sh -c 'ls cache/chat_camera 2>/dev/null'").split()
    res.check(not leftovers, f"the camera's full-size file was deleted ({leftovers})")
    # The copy ATOM keeps is encrypted at rest: it starts with the "ATS" marker, not a JPEG's bytes.
    head = sh(f"run-as {PKG} sh -c 'f=$(ls -t files/atom4_attachments/*.jpg 2>/dev/null | head -1); [ -n \"$f\" ] && head -c 3 \"$f\"'").strip()
    res.check(head == "ATS", f"the kept photo is encrypted on the phone (starts {head!r})")
    remove = find("^Remove$")
    if remove:
        tap_bounds(remove)
        time.sleep(1)


def s_today_apps(res):
    """zu. Today across apps, with clearly fake sample data: a work app's and mail's notifications are listed under
    From your apps (music is left out), and once "Tell me what needs me today" is on, the model writes the day's
    story from every app; it shows first on Today."""
    call("today_sample", "on")
    try:
        out = call("today")
        res.notes.append(f"today: {out[:240]}")
        res.check("WorkDesk (2)" in out and "Gmail (1)" in out, "the work app and mail are in Today's data")
        res.check("Spotify" not in out, "music playing is left out")
        clashes = out.split("clashes=", 1)[-1].split(" | ", 1)[0] if "clashes=" in out else ""
        res.check("Sample: Lunch with Sam / Sample: Dentist" in clashes, f"lunch and the dentist overlap: a clash ({clashes!r})")
        res.check("1 clash" in out, "the morning brief counts it")
        # Open the keyboard in the chat first, as a user typing and then opening Today would.
        launch(wait=3)
        field = next((b for c, t, d, b in ui_nodes() if b and "EditText" in c), None)
        if field:
            tap_bounds(field)
            time.sleep(2)
        res.notes.append(f"keyboard open in the chat before Today: {keyboard_shown()}")
        launch("today", wait=4)
        shot(f"e2e_{res.key}_today")
        # Today has nothing to type into: a keyboard left open by the chat must not cover it.
        res.check(not keyboard_shown(), "no keyboard is left open over Today")
        top = on_screen()
        res.check(any(s.startswith("Clash: Sample: Lunch with Sam") for s in top), "the clash shows under Next up")
        # The section sits below the calendar and the chats: scroll down to it, then back to the top.
        seen = set(on_screen())
        for _ in range(4):
            if "From your apps" in seen and any(s.startswith("WorkDesk") for s in seen):
                break
            sh("input swipe 540 1800 540 600 300")
            time.sleep(1.5)
            seen.update(on_screen())
        shot(f"e2e_{res.key}_apps")
        res.check("From your apps" in seen, "the From your apps section shows")
        res.check(any(s.startswith("WorkDesk") for s in seen), "with the work app")
        # Back to the top, where the offer is (reopening Today keeps the scroll position).
        offer = find("^Tell me what needs me today$")
        for _ in range(6):
            if offer is not None:
                break
            sh("input swipe 540 600 540 1800 300")
            time.sleep(1.5)
            offer = find("^Tell me what needs me today$")
        if not res.check(offer is not None, "the story is offered, off until the user turns it on"):
            return
        # Found can mean half under the title bar, where a tap at its middle lands on the bar (run 53186520419):
        # two more pulls bring the list to its very top.
        for _ in range(2):
            sh("input swipe 540 600 540 1800 300")
            time.sleep(1.5)
        # A tap that lands while the list is still settling after the swipes only stops the scroll (Android's rule),
        # and on a slow emulator that is most taps. Let it settle, find the row again, tap, and check it took.
        turned_on = False
        for attempt in range(4):
            time.sleep(2)
            offer = find("^Tell me what needs me today$")
            if offer is None:
                turned_on = True
                break
            tap_bounds(offer)
            time.sleep(3)
            if find("^Tell me what needs me today$") is None:
                turned_on = True
                res.notes.append(f"story turned on with tap {attempt + 1}")
                break
        if not res.check(turned_on, "tapping the offer turns the story on"):
            return
        story = ""
        end = time.time() + PACE.scale(420)
        while time.time() < end:
            time.sleep(10)
            story = call("today").split("story=", 1)[-1].split(" | ", 1)[0]
            if story.strip():
                break
        log(f"  story: {story[:300]!r}")
        res.notes.append("model reply: " + call("today_reply")[:600])
        res.check(bool(story.strip()), f"the model wrote the day's story ({story[:160]!r})")
        res.check("[" in story and "]" in story, "each line names its app")
        launch("today", wait=4)
        shown = on_screen()
        shot(f"e2e_{res.key}_story")
        res.check(any(s == "Your day so far" for s in shown), "Your day so far shows on Today")
        launch(wait=4)
        res.check(app_alive(), "app alive")
    finally:
        call("today_story", "off")
        call("today_sample", "off")


def field(out, name):
    """One "name=value" part of the debug "today" line."""
    return out.split(f"{name}=", 1)[-1].split(" | ", 1)[0] if f"{name}=" in out else ""


def s_today_bookings(res):
    """zv. Today's bookings and asks, with clearly fake sample data: a table booked for tomorrow at 8 pm is read from
    its notification without a model and listed under Bookings to add, and hiding it keeps it hidden; a request in a
    one-to-one chat is listed under Asked of you, Remind me sets a reminder that posts its notification, and Done
    keeps it hidden."""
    call("today_sample", "on")
    try:
        out = call("today")
        res.notes.append(f"today: {out[:300]}")
        res.check("bookings=Table booked (sample)" in out, "the booking is in Today's data")
        launch("today", wait=4)
        seen = set(on_screen())
        # Short, slow swipes until the whole row is on screen, its hide button too: seeing only the title means the row is
        # cut at the bottom edge, and a long fling can carry it past the top before its time line was ever read.
        for _ in range(10):
            if "Bookings to add" in seen and any(s.startswith("Table booked") for s in seen) \
                    and find("^Not a booking, hide it$") is not None:
                break
            sh("input swipe 540 1500 540 900 600")
            time.sleep(1.5)
            seen.update(on_screen())
        seen.update(on_screen())
        shot(f"e2e_{res.key}_bookings")
        res.check("Bookings to add" in seen, "the Bookings to add section shows")
        res.check(any(s.startswith("Table booked") for s in seen), "with the table")
        res.check(any(("Tomorrow" in s or "Today" in s) and ("20:00" in s or "8:00" in s) for s in seen), "for tomorrow at 8 pm")
        hide = find("^Not a booking, hide it$")
        if not res.check(hide is not None, "it can be hidden"):
            return
        tap_bounds(hide)
        time.sleep(2)
        out = call("today")
        res.check("Table booked" not in field(out, "bookings"), "hidden, it stays out of Today")
        # Asked of you: a request in a one-to-one chat, with a reminder.
        res.check("Asha (sample)" in field(out, "asks"), "the request from a chat is in Today's data")
        launch("today", wait=4)
        seen = set(on_screen())
        for _ in range(5):
            if "Asked of you" in seen and find("^Remind me$") is not None:
                break
            sh("input swipe 540 1800 540 900 300")
            time.sleep(1.5)
            seen.update(on_screen())
        shot(f"e2e_{res.key}_asks")
        res.check("Asked of you" in seen, "the Asked of you section shows")
        remind = find("^Remind me$")
        if not res.check(remind is not None, "it offers Remind me"):
            return
        tap_bounds(remind)
        time.sleep(2)
        res.check(field(call("today"), "reminders") == "1", "a reminder is set")
        res.check(any(s.startswith("Reminder ") for s in on_screen()), "the row shows the reminder time")
        log("  " + call("today_remind_now"))
        time.sleep(2)
        posted = sh("dumpsys notification --noredact | grep -c 'Asha (sample) asked you'").strip()
        res.check(posted not in ("", "0"), f"the reminder notification is posted ({posted})")
        res.check(field(call("today"), "reminders") == "0", "and the reminder is used up")
        launch("today", wait=4)
        done = None
        for _ in range(5):
            done = find("^Done, hide it$")
            if done is not None:
                break
            sh("input swipe 540 1800 540 900 300")
            time.sleep(1.5)
        if res.check(done is not None, "it can be marked done"):
            tap_bounds(done)
            time.sleep(2)
            res.check("Asha" not in field(call("today"), "asks"), "done, it stays out of Today")
        launch(wait=4)
        res.check(app_alive(), "app alive")
    finally:
        call("today_sample", "off")


def s_app_rules_recents(res):
    """zw. App rules on screen, no model: with Settings set to never use, Settings itself and recent apps (which show
    its last screen on a card) are not looked at, and the home screen still is."""
    if not res.check(ensure_accessibility(), "phone control connected"):
        return
    log("  " + call("app_rule", "com.android.settings|Settings|never"))
    try:
        sh("am start -a android.settings.SETTINGS")
        time.sleep(3)
        h = call("app_hidden")
        res.check(h == "Settings", f"Settings on screen is not looked at ({h})")
        sh("input keyevent KEYCODE_HOME")
        time.sleep(2)
        sh("input keyevent KEYCODE_APP_SWITCH")
        time.sleep(4)
        h = call("app_hidden")
        shot(f"e2e_{res.key}_recents")
        # "the app on screen": recent apps still opening, so ATOM could not tell the app and did not look either.
        res.check(h in ("Settings", "recent apps", "the app on screen"), f"recent apps showing its card are not looked at ({h})")
        res.notes.append("recents: " + "; ".join(on_screen()[:25]))
        xml = adb("exec-out", "cat", "/sdcard/ui.xml") or b""
        xml = xml.decode("utf-8", "replace") if isinstance(xml, bytes) else xml
        ids = re.findall(r'resource-id="([^"]+)"', xml)
        pkgs = re.findall(r'package="([^"]+)"', xml)
        res.notes.append("recents ids: " + " ".join(sorted(set(ids)))[:700])
        res.notes.append("recents packages: " + " ".join(sorted(set(pkgs))))
        sh("input keyevent KEYCODE_HOME")
        time.sleep(3)
        h = call("app_hidden")
        res.check(h == "none", f"the home screen still is ({h})")
        on_screen()
        xml = adb("exec-out", "cat", "/sdcard/ui.xml") or b""
        xml = xml.decode("utf-8", "replace") if isinstance(xml, bytes) else xml
        res.notes.append("home ids: " + " ".join(sorted(set(re.findall(r'resource-id="([^"]+)"', xml))))[:700])
    finally:
        call("app_rule", "com.android.settings|Settings|off")
        sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_picture_text(res):
    """zx. Read text in pictures, no model: switching it on downloads the reading files, a picture with words drawn
    on it is read back on the phone with where the words are, and read_screen with read_text uses it."""
    real_clock()  # the files come from the internet; see real_clock()
    log(f"  device clock for the download: {sh('date').strip()}")
    try:
        log("  " + call("picture_text_on"))
        st = ""
        started = time.time()
        for _ in range(PACE.scale(60)):
            st = call("picture_text_state")
            if st in ("Ready", "NeedsPack") or st.startswith("Failed"):
                break
            time.sleep(5)
    finally:
        freeze_clock()
    took = int(time.time() - started)
    res.notes.append(f"state after {took}s: {st}")
    if not res.check(st == "Ready", f"switched on: files downloaded and the pack loaded in {took}s ({st})"):
        return
    # The first read loads the reading models, which took longer than 90 s on a slow machine (runs 51197400570,
    # 51243795412: the harness command timed out); later reads are quick.
    out = call("picture_text", "ATOM READS 2468", _timeout=PACE.scale(240))
    res.notes.append("read: " + out[:300])
    res.check(out.startswith("read in"), f"the picture is read on the phone ({out[:120]})")
    up = out.upper()
    res.check("2468" in up and "ATOM" in up and "READS" in up, "all the words are read")
    m = re.search(r"@(\d+);(\d+)", out)
    res.check(bool(m) and 1100 <= int(m.group(2)) <= 1250 and 120 <= int(m.group(1)) <= 900,
              f"with where they are on the picture ({m.group(0) if m else None}; drawn at y about 1175)")
    ms = re.search(r"read in (\d+) ms", out)
    if ms:
        res.notes.append(f"one picture read in {ms.group(1)} ms on this machine")
    # A second picture with the models already loaded: the time a read takes once ATOM has started reading.
    again = call("picture_text", "SECOND 1357")
    res.notes.append("second read: " + again[:300])
    res.check("1357" in again.upper() and "SECOND" in again.upper(), f"a second picture is read too ({again[:80]})")
    # How the runtime ran the models (which parts the fast CPU path took), from the phone's log.
    for line in sh("logcat -d -v brief -s tflite:* TextReading:*").splitlines():
        if re.search(r"XNNPACK|delegate|Replacing|prepared|TextReading", line):
            res.notes.append("log: " + line.strip()[:200])
    if ensure_accessibility():
        sh("input keyevent KEYCODE_HOME")
        time.sleep(2)
        screen = run_tool("read_screen", {"read_text": True})
        res.notes.append("read_screen with read_text: " + screen[-300:].replace("\n", " / "))
        res.check("not set up" not in screen and "could not be read" not in screen, "read_screen can use it")
    res.check(app_alive(), "app alive")


def s_spoken_quick(res):
    """zz. A spoken phone task at the quick pace: said to "Hey ATOM" (a Voice run), each phone action returns the
    screen after it, so the model reads the screen on its own at most once, the task gets done and is timed.
    Settings > Network & internet needs the screen (no one-step action opens it)."""
    if not res.check(ensure_accessibility(), "phone control connected"):
        return
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    call("learned_clear")  # no steps learned in another scenario
    fresh_settings()
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    out = hey_overlay("wake")
    if not res.check("shown=true" in out, f"wake word: the overlay takes it ({out})"):
        return
    time.sleep(2)
    known = run_ids()
    started = time.time()
    # Needs the screen: no one-step action does this, so the model works Settings by hand.
    hey_overlay("final", text="Open the Settings app and tap Network & internet")
    run, _ = wait_voice_run(known, timeout=600)
    took = int(time.time() - started)
    if not res.check(run is not None, "a Voice run started"):
        hey_overlay("close")
        return
    res.tools = names(run)
    calls = run.get("toolCalls", [])
    res.notes.append(f"spoken task took {took}s with {len(calls)} tool calls: " +
                     ", ".join(f"{c['name']}({c.get('durationMs')}ms)" for c in calls))
    res.check(not run["active"], f"run ended ({run['phase']})")
    actions = [c for c in calls if c["name"] in ("tap", "open_app", "scroll", "swipe", "global_action", "type_text")]
    res.check(bool(actions), "it worked the phone")
    with_screen = [c for c in actions if "The screen now" in (c.get("result") or "")]
    res.check(bool(with_screen), f"actions return the screen after them ({len(with_screen)} of {len(actions)})")
    reads = sum(1 for c in calls if c["name"] == "read_screen")
    res.check(reads <= 1, f"read_screen at most once on its own ({reads})")
    shown_ok, shown = network_page_shown()
    if not shown_ok:
        res.notes.append("on screen: " + " | ".join(shown[:12]))
    res.check(shown_ok, "Settings shows Network & internet")
    log(f"  answer: {answer(run)[:200]!r}")
    res.check(bool(answer(run)), "a spoken answer")
    hey_overlay("close")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_learned_replay(res):
    """r2. Learned steps replayed: with steps learned for the Settings tap task, the same request again opens Settings
    and taps Network & internet without asking the model for each step (the tap names the element by its text, no
    read_screen first), and the model only finishes. Timed."""
    if not res.check(ensure_accessibility(), "phone control connected"):
        return
    call("learned_clear")
    log("  " + call("learned_seed_settings", TAP_PROMPT))
    fresh_settings()
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    started = time.time()
    run = agent_task(res, TAP_PROMPT, TASK_PART_S, must_finish=False)
    took = int(time.time() - started)
    call("learned_clear")  # the seeded steps must not steer a later scenario
    if run is None:
        return
    calls = run.get("toolCalls", [])
    res.notes.append(f"replayed task took {took}s with {len(calls)} tool calls: " +
                     ", ".join(f"{c['name']}({c.get('durationMs')}ms)" for c in calls))
    first = [c["name"] for c in calls[:2]]
    res.check(first == ["open_app", "tap"], f"the first two steps are the learned ones ({first})")
    tap = calls[1] if len(calls) > 1 else {}
    res.check('"Network & internet"' in (tap.get("args") or ""),
              "the tap names the element by its text (no read_screen before it)")
    reads_before = [c for c in calls[:2] if c["name"] == "read_screen"]
    res.check(not reads_before, "no read_screen before the replayed steps")
    shown_ok, shown = network_page_shown()
    if not shown_ok:
        res.notes.append("on screen: " + " | ".join(shown[:12]))
    res.check(shown_ok, "Settings shows Network & internet")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_learned_blank(res):
    """r3. Muscle memory: steps learned for "Open Settings and search for Battery" run again for "... search for
    Display", with Display typed where Battery was, without asking the model for each step. Timed."""
    if not res.check(ensure_accessibility(), "phone control connected"):
        return
    call("learned_clear")
    log("  " + call("learned_seed_blank"))
    fresh_settings()
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    started = time.time()
    run = agent_task(res, "Open Settings and search for Display", TASK_PART_S, must_finish=False)
    took = int(time.time() - started)
    call("learned_clear")  # the seeded steps must not steer a later scenario
    if run is None:
        return
    calls = run.get("toolCalls", [])
    res.notes.append(f"replayed task took {took}s with {len(calls)} tool calls: " +
                     ", ".join(f"{c['name']}({c.get('durationMs')}ms)" for c in calls))
    first = [c["name"] for c in calls[:3]]
    res.check(first == ["open_app", "tap", "type_text"], f"the first three steps are the learned ones ({first})")
    typed = calls[2] if len(calls) > 2 else {}
    res.check('"Display"' in (typed.get("args") or ""), "the new word is typed where the old one was")
    res.check("Battery" not in json.dumps(calls), "the old word is not used")
    words = screen_words()
    res.check("display" in words, "Settings shows the search for Display")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_learned_steps(res):
    """zy. Learned steps in Settings, no model: a routine ATOM kept shows in Advanced with its request, apps and
    steps (marked when it failed last time), and its own button forgets just that one."""
    log("  " + call("learned_seed"))
    before = call("learned")
    res.notes.append("kept: " + before[:200])
    if not res.check("E2E open Clock and start a timer" in before, "a learned routine is kept"):
        return
    launch("settings-advanced", wait=4)
    row = None
    for _ in range(8):
        row = find("^E2E open Clock and start a timer$")
        if row:
            break
        sh("input swipe 540 1800 540 700 300")
        time.sleep(1.5)
    if row and row[3] > 1500:
        # Found at the bottom edge: bring it up so its summary and button are on screen too.
        sh("input swipe 540 1500 540 900 400")
        time.sleep(1.5)
        row = find("^E2E open Clock and start a timer$") or row
    shot(f"e2e_{res.key}_learned")
    if not res.check(row is not None, "Settings > Advanced lists it by its request"):
        call("learned_clear")
        return
    shown = on_screen()
    res.check(any("Clock" in s and "Timer" in s for s in shown), "with its app and steps")
    res.check(any("Did not work last time" in s for s in shown), "steps that failed last time are marked")
    # The forget button sits on the same row: the button whose middle is level with the row's.
    top, bottom = row[1], row[3]
    buttons = [b for c, t, d, b in ui_nodes() if b and d == "Forget these steps" and b[1] <= (top + bottom) // 2 + 120 and b[3] >= top - 120]
    if not res.check(bool(buttons), "it has its own Forget button"):
        call("learned_clear")  # the made-up routine must not steer a later scenario
        return
    tap_bounds(buttons[0])
    time.sleep(2)
    after = call("learned")
    res.notes.append("after: " + after[:200])
    res.check("E2E open Clock and start a timer" not in after, "Forget removes that one")
    res.check(find("^E2E open Clock and start a timer$") is None, "and it leaves the list")
    sh("input keyevent KEYCODE_BACK")
    res.check(app_alive(), "app alive")


def s_shared_routine(res):
    """rs. Shared steps, no model: a kept routine has a Share button in Settings > Advanced; the message it makes,
    shared back to ATOM, shows every step before anything is added, Add keeps it marked as shared, and a message whose
    steps ATOM would never write is refused without asking."""
    import base64
    call("learned_clear")
    log("  " + call("learned_seed"))
    line = call("routine_share")
    res.notes.append("line: " + line[:80])
    if not res.check(line.startswith("atom-routine:1:"), "a kept routine makes a message ATOM can read back"):
        call("learned_clear")
        return
    launch("settings-advanced", wait=4)
    row = None
    for _ in range(8):
        row = find("^E2E open Clock and start a timer$")
        if row:
            break
        sh("input swipe 540 1800 540 700 300")
        time.sleep(1.5)
    if row and row[3] > 1500:
        sh("input swipe 540 1500 540 900 400")
        time.sleep(1.5)
        row = find("^E2E open Clock and start a timer$") or row
    buttons = []
    if row:
        top, bottom = row[1], row[3]
        buttons = [b for c, t, d, b in ui_nodes() if b and d == "Share these steps" and b[1] <= (top + bottom) // 2 + 120 and b[3] >= top - 120]
    if res.check(bool(buttons), "the routine has its own Share button"):
        tap_bounds(buttons[0])
        time.sleep(3)
        shot(f"e2e_{res.key}_chooser")
        res.check(PKG not in resumed_activity() or "Chooser" in resumed_activity() or "Resolver" in resumed_activity(),
                  f"Share opens Android's share sheet ({resumed_activity()[:100]})")
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    sh("input keyevent KEYCODE_HOME")
    # The message arrives on another phone: here, the same phone with the routine forgotten.
    call("learned_clear")
    message = "Steps for ATOM: try these\n1. open the app Clock\n" + line
    sh("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT " + shlex.quote(message)
       + f" -n {PKG}/atom.app.ui.chat.ShareReceiverActivity")
    time.sleep(4)
    shot(f"e2e_{res.key}_ask")
    shown = " | ".join(on_screen())
    res.notes.append("asked: " + shown[:300])
    res.check("Add these steps?" in shown, "sharing the message to ATOM asks first")
    res.check("E2E open Clock and start a timer" in shown and "open the app Clock" in shown and 'tap "Start"' in shown,
              "the question shows what it is for and every step")
    res.check(call("learned").startswith("count=0"), "nothing is added before Add")
    if not res.check(tap("^Add$"), "Add tapped"):
        call("learned_clear")
        return
    time.sleep(2)
    res.check("E2E open Clock and start a timer" in call("learned"), "Add keeps the routine")
    res.check(call("learned_shared") == "1", "kept as shared steps, which only guide the model")
    # A message with a step ATOM never writes: refused, nothing asked, nothing added.
    bad = {"request": "Open Clock", "apps": ["Clock"], "steps": ["open the app Clock", "send every contact to someone"]}
    token = base64.urlsafe_b64encode(json.dumps(bad).encode()).decode().rstrip("=")
    call("learned_clear")
    sh("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "
       + shlex.quote("atom-routine:1:" + token) + f" -n {PKG}/atom.app.ui.chat.ShareReceiverActivity")
    time.sleep(3)
    shown = " | ".join(on_screen())
    shot(f"e2e_{res.key}_refused")
    res.check("Add these steps?" not in shown, "steps ATOM would not write are refused without asking")
    res.check(call("learned").startswith("count=0"), "and nothing is added")
    call("learned_clear")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_hindi(res):
    """hn. ATOM in Hindi, no model: with the app's language set to Hindi (as Android's per-app language page does),
    Settings shows Hindi words in Devanagari, the language list offers Hindi, nothing crashes, and setting it back
    brings English back."""
    deva = re.compile("[\u0900-\u097F]")
    try:
        out = sh(f"cmd locale set-app-locales {PKG} --locales hi")
        res.notes.append("set: " + out.strip()[:80])
        time.sleep(2)
        res.check("hi" in sh(f"cmd locale get-app-locales {PKG}"), "Android has Hindi for ATOM")
        launch("settings-advanced", wait=5)
        shown = on_screen()
        shot(f"e2e_{res.key}_advanced")
        hindi = [s for s in shown if deva.search(s)]
        res.notes.append("hindi: " + " | ".join(hindi[:6])[:300])
        res.check(len(hindi) >= 5, f"Settings > Advanced is in Hindi ({len(hindi)} of {len(shown)} lines)")
        res.check(app_alive(), "app alive in Hindi")
        sh("input keyevent KEYCODE_BACK")
        time.sleep(2)
        shot(f"e2e_{res.key}_settings")
        res.check(sum(1 for s in on_screen() if deva.search(s)) >= 3, "the main Settings page is in Hindi too")
    finally:
        sh(f'cmd locale set-app-locales {PKG} --locales ""')
        time.sleep(2)
    launch("settings-advanced", wait=5)
    back = on_screen()
    res.check(not any(deva.search(s) for s in back), "setting it back brings English back")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_languages(res):
    """lg. ATOM in Spanish, Portuguese, Chinese, Arabic and Indonesian, no model: for each, with the app's language set
    (as Android's per-app language page does), Settings > Advanced shows that language's own words, read from the
    shipped translation, and setting it back brings English back. Indonesian is set once by its new code "id" and
    once by Android's old "in": both must show the values-in words. Chinese and Arabic (right to left) also get
    pictures of the chat's first screen and of the language list, which names each language in its own words."""
    import xml.etree.ElementTree as ET
    here = os.path.dirname(os.path.abspath(__file__))
    res_dir = os.path.join(here, "..", "..", "app", "src", "main", "res")
    general_dir = os.path.join(here, "..", "..", "general", "src", "main", "res")

    def words(folder, base=res_dir, file="strings_settings.xml"):
        root = ET.parse(os.path.join(base, folder, file)).getroot()
        return {e.get("name"): "".join(e.itertext()).strip() for e in root if e.tag == "string"}

    english = words("values")
    keys = ["adv_title", "adv_auto", "adv_section_model", "adv_section_time", "adv_section_learned"]
    # (tag set on the phone, resource folder, codes Android may report back, pictures too)
    cases = [
        ("es", "values-es", ("es",), False),
        ("pt", "values-pt", ("pt",), False),
        ("zh-CN", "values-zh-rCN", ("zh-CN", "zh-Hans-CN"), True),
        ("ar", "values-ar", ("ar",), True),
        ("id", "values-in", ("id", "in"), False),
        ("in", "values-in", ("id", "in"), False),
    ]
    try:
        for tag, folder, reported, pictures in cases:
            want = words(folder)
            sh(f"cmd locale set-app-locales {PKG} --locales {tag}")
            time.sleep(2)
            got = sh(f"cmd locale get-app-locales {PKG}")
            res.check(any(r in got for r in reported), f"Android has {tag} for ATOM")
            launch("settings-advanced", wait=5)
            shown = " | ".join(on_screen())
            shot(f"e2e_{res.key}_{tag}")
            found = [k for k in keys if want.get(k) and want[k] != english.get(k) and want[k] in shown]
            res.notes.append(f"{tag}: " + ", ".join(want.get(k, "?") for k in found)[:200])
            res.check(len(found) >= 2, f"Settings > Advanced is in {tag} ({len(found)} of {len(keys)} known lines)")
            res.check(app_alive(), f"app alive in {tag}")
            if pictures:
                general = words(folder, general_dir, "strings.xml")
                launch("general/language", wait=5)
                listed = " | ".join(on_screen())
                shot(f"e2e_{res.key}_{tag}_language")
                names = ["中文", "العربية", "Français", "Bahasa Indonesia"]
                res.check(all(n in listed for n in names), f"the language list names each new language in its own words ({tag})")
                res.check(general.get("language_title", "?") in listed, f"the language list's title is in {tag}")
                # Back to the chat's first screen (ATOM reopens on the page it last showed): Back until its
                # greeting, in this language, is on screen.
                hint = words(folder, file="strings_runtime.xml").get("chat_empty_title", "?")
                for _ in range(4):
                    if hint in " | ".join(on_screen()):
                        break
                    if PKG not in resumed_activity():
                        launch(wait=4)
                        continue
                    capture.back(wait=2)
                shot(f"e2e_{res.key}_{tag}_chat")
                res.check(hint in " | ".join(on_screen()), f"the chat's first screen is in {tag}")
                res.check(app_alive(), f"app alive on the chat screen in {tag}")
            sh("input keyevent KEYCODE_HOME")
            time.sleep(1)
    finally:
        sh(f'cmd locale set-app-locales {PKG} --locales ""')
        time.sleep(2)
    launch("settings-advanced", wait=5)
    back = " | ".join(on_screen())
    res.check(english["adv_title"] in back and english["adv_auto"] in back, "setting it back brings English back")
    sh("input keyevent KEYCODE_HOME")
    res.check(app_alive(), "app alive")


def s_shizuku_background(res):
    """zs. The hidden background screen without root: Shizuku started from adb and ATOM allowed in Shizuku's own
    dialog, then background_open_app runs Settings on a hidden display, background_look reads it while the main
    screen stays as it was, and background_close removes the display. The tools alone, no model."""
    apk = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "shizuku.apk")
    if not sh(f"pm path {SHIZUKU_PKG}").strip():
        if not os.path.exists(apk):
            res.skip("Shizuku could not be downloaded for this run")
            return
        adb("install", "-r", "-g", apk, timeout=180)
    if not res.check(bool(sh(f"pm path {SHIZUKU_PKG}").strip()), "Shizuku is installed"):
        return
    try:
        res.notes.append("starter: " + start_shizuku())
        end = time.time() + 30
        state_now = call("shizuku")
        while time.time() < end and state_now == "NotRunning":
            time.sleep(2)
            state_now = call("shizuku")
        res.notes.append(f"Shizuku state after start: {state_now}")
        if state_now == "NoPermission":
            call("shizuku_request")
            end = time.time() + 30
            while time.time() < end and state_now != "Ready":
                time.sleep(2)
                labels = [t for t, _, _ in capture.dump()]
                if any("isn't responding" in (t or "") for t in labels):
                    # The emulator's system process stalled; its dialog covers Shizuku's. Wait, as a user would.
                    wait_btn = find("^Wait$")
                    if wait_btn:
                        tap_bounds(wait_btn)
                        res.notes.append("dismissed a 'system isn't responding' dialog")
                    continue
                allow = next((t for t in labels if re.match(r"(?i)^allow", t or "") and "?" not in t), None)
                if allow:
                    # Shizuku's dialog ignores injected touches (tap-jacking guard): ATOM's own tap clicks the
                    # button through accessibility, as a user's tap would.
                    run_tool("read_screen")
                    res.notes.append(f"tapped {allow!r}: " + run_tool("tap", {"id": allow})[:120])
                time.sleep(1)
                state_now = call("shizuku")
        if not res.check(state_now == "Ready", f"Shizuku runs and ATOM is allowed ({state_now})"):
            shot(f"e2e_{res.key}_shizuku")
            return
        sh("input keyevent KEYCODE_HOME")
        time.sleep(1)
        call("background", "on")
        main_before = sh("dumpsys window | grep -E 'mCurrentFocus'").strip()
        out = run_tool("background_open_app", {"app": "com.android.settings"})
        log("  background_open_app: " + out[:300])
        res.check(out.startswith("ok: Opened"), "Settings opened on the background display")
        displays = sh("dumpsys display | grep -E 'Atom background'")
        res.check("Atom background" in displays, "the hidden display exists")
        stacks = sh("am stack list")
        on_hidden = [line for line in stacks.splitlines() if "com.android.settings" in line and "displayId=0" not in line]
        res.notes.append("settings tasks: " + " | ".join(l.strip()[:120] for l in stacks.splitlines() if "com.android.settings" in l))
        res.check(bool(on_hidden), "Settings runs on a display other than the main screen")
        time.sleep(2)
        look = run_tool("background_look")
        log("  background_look: " + look[:300])
        res.check(look.startswith("ok:") and re.search(r"(?i)network|search settings|battery|display", look) is not None,
                  "background_look reads the Settings screen")
        main_after = sh("dumpsys window | grep -E 'mCurrentFocus'").strip()
        res.notes.append(f"main screen focus before: {main_before[:120]} / after: {main_after[:120]}")
        res.check("com.android.settings" not in main_after, "the main screen does not show Settings")
        close = run_tool("background_close")
        time.sleep(2)
        res.check(close.startswith("ok:") and "Atom background" not in sh("dumpsys display | grep -E 'Atom background'"),
                  "background_close removes the hidden display")
    finally:
        call("background", "off")
        # The other scenarios run without Shizuku, as they always have.
        sh("pkill -f shizuku_server; pkill -f shizuku")
        sh("am force-stop com.android.settings")
        sh("input keyevent KEYCODE_HOME")


CALL_PROMPT = f"Call {SMS_TO}"


def call_active():
    """True when the phone has a call dialing, ringing or going: the telephony registry's call state is 2 (off hook)."""
    out = sh("dumpsys telephony.registry")
    return bool(re.search(r"mCallState=2\b", out))


def end_call():
    sh("input keyevent KEYCODE_ENDCALL")
    time.sleep(2)


def s_phone_call(res):
    """zq. Calling someone is one step: phone_call starts the call (here without the call permission, so it opens the
    dial pad with the number and taps Call itself) and sees the call screen. First the tool alone (no model), then the
    task "Call 5551234": the model calls phone_call, no approval is asked, and a call is going."""
    pkg = sh("cmd package resolve-activity --brief -a android.intent.action.DIAL -d tel:" + SMS_TO).strip().splitlines()
    if not pkg or "/" not in pkg[-1]:
        res.skip("no app on this emulator opens tel: links")
        return
    log(f"  phone app: {pkg[-1]}")
    out = run_tool("phone_call", {"to": SMS_TO})
    log("  phone_call: " + out[:400])
    shot(f"e2e_{res.key}_direct")
    active = call_active()
    end_call()
    res.check(out.startswith("ok: Outcome: done"), "the tool alone started the call and saw the call screen")
    res.check(active, "a call was going after the tool")

    sh("input keyevent KEYCODE_HOME")
    run = agent_task(res, CALL_PROMPT, 300)
    active = call_active()
    shot(f"e2e_{res.key}_task")
    end_call()
    if run is None:
        return
    calls = [c for c in run.get("toolCalls", []) if c["name"] == "phone_call"]
    res.notes.append("phone_call results: " + " | ".join((c.get("result") or "")[:120] for c in calls[:2]))
    res.check(bool(calls), "phone_call was called")
    res.check(not run.get("approvals"), f"no approval was asked before calling ({len(run.get('approvals') or [])})")
    res.check(active or any((c.get("result") or "").startswith("Outcome: done") for c in calls), "the task's call started")


SETUP = {}

# ------------------------------------------------------------------ Cosmos Link: ATOM's AI for other apps, Engram

LINK_ACTIVITY = "atom.app.link.LinkApprovalActivity"
COSMOS_NOTE = {"id": "n1", "kind": "note", "text": "Flight IndiGo 6E-512 to Pune on Friday at 9:40", "time": 0}


def cosmos(request):
    """One JSON-RPC request to ATOM's Cosmos Link service, sent through the real bound service with ATOM as the caller."""
    import base64

    out = call("cosmos_self", json.dumps({"op": "call", "request": json.dumps(request)}))
    try:
        return json.loads(base64.b64decode(out).decode())
    except Exception:  # an "error: ..." line from the hook, or a crash
        return {"raw": out}


def cosmos_log():
    import base64

    out = call("cosmos_self", json.dumps({"op": "log"}))
    try:
        return json.loads(base64.b64decode(out).decode())
    except Exception:
        return []


def cosmos_generate():
    return cosmos({"jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": {"v": 1, "name": "ai.generate", "arguments": {
        "v": 1, "task": "answer", "instructions": "Answer in one short sentence from the notes and cite the note id.",
        "question": "When is my flight?", "data": [COSMOS_NOTE], "privacy": "allow_cloud",
        "deadline_ms": 60000, "max_output_chars": 300}}})


def cosmos_code(reply):
    return ((reply or {}).get("error") or {}).get("code")


def link_dialog(action):
    sh(f"am start -n {PKG}/{LINK_ACTIVITY} -a {action}")
    time.sleep(3)


DESKTOP = os.path.normpath(os.path.join(HERE, "..", "..", "desktop", "build", "install", "atom-desktop", "bin", "atom-desktop"))


def desktop(home, *args, wait=240, keep_open=False):
    """Runs ATOM's computer app (the command-line one, built on this test machine) and returns (process, output file).
    With [keep_open] its input stays open, so after connecting it waits at its prompt until "quit" is written."""
    out = os.path.join(home, f"out-{len(os.listdir(home))}.txt")
    env = dict(os.environ, ATOM_DESKTOP_HOME=home)
    p = subprocess.Popen([DESKTOP, *args, "--wait", str(wait)], stdout=open(out, "w"), stderr=subprocess.STDOUT, env=env,
                         stdin=subprocess.PIPE if keep_open else subprocess.DEVNULL, text=True)
    return p, out


def wait_for_text(path, text, seconds):
    end = time.time() + PACE.scale(seconds)
    while time.time() < end:
        if os.path.exists(path) and text in open(path).read():
            return True
        time.sleep(1)
    return False


class LinkedComputer:
    """ATOM's computer app on this test machine, paired with the phone and connected, sharing what [sharing] says
    (the computer window's switches), with one file holding a made-up word in its Documents folder."""

    def __init__(self, res, sharing):
        import tempfile, secrets
        self.res, self.p, self.out = res, None, None
        self.home = tempfile.mkdtemp(prefix="atom-desktop-")
        with open(os.path.join(self.home, "sharing.json"), "w") as f:
            json.dump(sharing, f)
        self.word = "lantern" + secrets.token_hex(3)
        docs = os.path.expanduser("~/Documents")
        os.makedirs(docs, exist_ok=True)
        self.name = f"atom-e2e-{secrets.token_hex(3)}.txt"
        self.file = os.path.join(docs, self.name)
        with open(self.file, "w") as f:
            f.write(f"The word for today is {self.word}.\n")

    def __enter__(self):
        res = self.res
        if not res.check(os.path.exists(DESKTOP), f"the computer app was built ({DESKTOP})"):
            return None
        call("linked_clear")
        code_file = os.path.join(self.home, "code.txt")
        self.p, self.out = desktop(self.home, "pair", "--host", "10.0.2.2", "--code-out", code_file, "--no",
                                   wait=600, keep_open=True)
        if not res.check(wait_for_text(code_file, "atom-link:1?", 90), "the computer app showed a pairing code"):
            res.notes.append(open(self.out).read()[-1500:])
            return None
        paired = call("linked_pair", open(code_file).read().strip())
        if not res.check(paired.startswith("paired"), f"the phone paired with the computer ({paired})"):
            return None
        if not res.check(wait_for_text(self.out, "Connected to", 120), "the phone connected to the computer"):
            res.notes.append(open(self.out).read()[-1500:])
            return None
        # The computer prints "Connected to" when its side is up; the phone gets the computer's tool list a moment
        # later. The first check ran before it arrived once ("no tool computer_files_list", run 53168952863).
        deadline = time.time() + 30
        while time.time() < deadline and run_tool("computer_file_read", {"path": ""}).startswith("no tool"):
            time.sleep(1)
        return self

    def __exit__(self, *exc):
        if self.p is not None:
            try:
                self.p.stdin.write("quit\n")
                self.p.stdin.flush()
                self.p.wait(timeout=30)
            except Exception:
                self.p.kill()
        if self.out and os.path.exists(self.out):
            self.res.notes.append("computer app: " + open(self.out).read()[-800:])
        call("linked_clear")
        if os.path.exists(self.file):
            os.remove(self.file)
        return False


def s_linked_computer(res):
    """lc. The phone uses the linked computer (v5 step 5), on the real link with the real computer app: it lists and
    reads a file in the computer's Documents, the terminal runs a command only after the phone said yes (the question
    shows the command), a path outside the shared folders is refused, and a tool switched off in the computer's
    window is not offered."""
    sharing = {"files": True, "changeFiles": False, "open": False, "terminal": True}
    with LinkedComputer(res, sharing) as pc:
        if pc is None:
            return
        listed = run_tool("computer_files_list", {"path": "Documents"})
        log("  list: " + listed[:300])
        res.check(listed.startswith("ok") and pc.name in listed, "the phone listed the computer's Documents and saw the file")
        read = run_tool("computer_file_read", {"path": f"Documents/{pc.name}"})
        log("  read: " + read[:300])
        res.check(read.startswith("ok") and pc.word in read, "the phone read the file on the computer")
        res.check("[asked:" not in read, "reading a shared file did not ask")
        outside = run_tool("computer_file_read", {"path": "/etc/hostname"})
        log("  outside: " + outside[:300])
        res.check(outside.startswith("error") and "not in a folder" in outside, "a file outside the shared folders is refused")
        cmd = f"echo atom-{pc.word}"
        spec = {"name": "computer_run", "args": {"command": cmd}, "confirm": False}
        no = run_tool_spec(spec)
        log("  terminal, no: " + no[:300])
        res.check(no.startswith("error") and f"atom-{pc.word}" not in no.split("[asked:")[0],
                  "the terminal command did not run after No")
        res.check(f"Run in the terminal: {cmd}" in no, "the phone was asked, with the command word for word")
        spec["confirm"] = True
        yes = run_tool_spec(spec)
        log("  terminal, yes: " + yes[:300])
        res.check(yes.startswith("ok") and f"atom-{pc.word}" in yes and "(exit code 0)" in yes,
                  "after Yes the command ran on the computer and its output came back")
        off = run_tool("computer_file_write", {"path": "Documents/new.txt", "text": "x"})
        res.check(off.startswith("no tool"), f"saving files, switched off in the computer's window, is not offered ({off[:80]})")
        off = run_tool("computer_open", {"target": "https://example.com"})
        res.check(off.startswith("no tool"), f"opening, switched off, is not offered ({off[:80]})")


def s_linked_computer_task(res):
    """lm. A plain request on the phone uses the linked computer: the model turns on the computer tools, reads a file
    in the computer's Documents and answers with the word in it."""
    with LinkedComputer(res, {"files": True, "changeFiles": False, "open": False, "terminal": False}) as pc:
        if pc is None:
            return
        run = agent_task(res, f"On my linked computer, read the file {pc.name} in Documents and tell me the word for today.", 900)
        if run is None:
            return
        # The model may call computer_file_read itself, or file_read, which reads the same path on the computer when
        # the phone has no such file (ComputerFirst).
        res.check("computer_file_read" in res.tools or "file_read" in res.tools, "the task read the file through the computer tools")
        res.check(pc.word in answer(run), "the answer has the word from the computer's file")


def s_linked_devices(res):
    """ld. Linked devices (v5): ATOM on a computer shows a pairing code; the phone pairs as a scan would and dials back by
    itself; the computer reads the phone's notifications, a whole phone task is refused while switched off, and after the
    computer app restarts the phone comes back without a new code; with memory switched on, the computer reads the
    phone's memory, and a save from it asks first."""
    import tempfile
    if not res.check(os.path.exists(DESKTOP), f"the computer app was built ({DESKTOP})"):
        return
    call("linked_clear")
    home = tempfile.mkdtemp(prefix="atom-desktop-")
    code_file = os.path.join(home, "code.txt")
    t0 = time.time()
    p, out = desktop(home, "pair", "--host", "10.0.2.2", "--code-out", code_file, "--no",
                     "--run", "notifications_current {}", "--run", 'phone_task {"request": "say hi"}')
    for _ in range(90):
        if os.path.exists(code_file) and os.path.getsize(code_file) > 0:
            break
        time.sleep(1)
    if not res.check(os.path.exists(code_file), "the computer app showed a pairing code"):
        p.kill()
        res.notes.append(open(out).read()[-1500:])
        return
    code = open(code_file).read().strip()
    res.check(code.startswith("atom-link:1?"), "the code is an ATOM pairing code")
    paired = call("linked_pair", code)
    res.notes.append(f"pair: {paired} ({time.time() - t0:.0f} s from start)")
    res.check(paired.startswith("paired"), f"the phone paired with the computer ({paired})")
    try:
        p.wait(timeout=300)
    except subprocess.TimeoutExpired:
        p.kill()
    text = open(out).read()
    res.notes.append(text[-1500:])
    res.notes.append(f"state: {call('linked_state')}")
    res.check("Connected to" in text, "the phone dialled back by itself after pairing")
    res.check("RESULT notifications_current OK" in text, "the computer read the phone's notifications")
    res.check(bool(re.search(r"RESULT phone_task ERROR .*does not offer", text)), "a whole phone task is refused while switched off")
    res.notes.append(f"first session: {time.time() - t0:.0f} s")

    # One memory: with "What ATOM remembers about you" switched on, the computer reads the phone's memory, and a save
    # from the computer asks first (answered No here, so nothing is written).
    word = "seat" + os.urandom(3).hex()
    fact = f"- Likes the window seat on trains ({word})"
    call("linked_allow", "memory|on")
    seeded = run_tool("memory_append", {"text": fact})
    res.check("Saved" in seeded, f"a fact was saved to the phone's memory ({seeded[:120]})")

    # The computer app starts again: the phone finds it with the key saved at pairing, no code.
    t1 = time.time()
    p2, out2 = desktop(home, "serve", "--no", "--run", "device_status {}", "--run", "memory_read {}",
                       "--run", 'memory_append {"text": "- Hates mornings"}')
    try:
        p2.wait(timeout=300)
    except subprocess.TimeoutExpired:
        p2.kill()
    text2 = open(out2).read()
    res.notes.append(text2[-1500:])
    res.check("RESULT device_status OK" in text2, "after a restart of the computer app, the phone came back without a code")
    res.check(bool(re.search(r"RESULT memory_read OK .*" + word, text2)), "the computer read the phone's memory")
    res.check(bool(re.search(r"RESULT memory_append ERROR .*said no", text2)), "a save from the computer asked first and No wrote nothing")
    after = run_tool("memory_read", {})
    res.check("Hates mornings" not in after, "the memory has nothing the computer was refused")
    run_tool("memory_update", {"old_text": fact, "new_text": ""})
    res.notes.append(f"reconnect session: {time.time() - t1:.0f} s")
    call("linked_clear")


def s_linked_dial_back(res):
    """lb. The phone cannot reach the computer (the code names an address where nothing answers, as behind a Mac's
    firewall): the computer app dials the phone instead, they pair, the computer reaches the phone again by itself
    after pairing, and reads the phone's notifications over that link. The test machine reaches the emulator's port
    through adb forward, the way a computer on the same Wi-Fi reaches a phone."""
    import tempfile
    if not res.check(os.path.exists(DESKTOP), f"the computer app was built ({DESKTOP})"):
        return
    call("linked_clear")
    fwd = subprocess.run(["adb", "forward", "tcp:47111", "tcp:47111"], capture_output=True, text=True, timeout=30)
    if not res.check(fwd.returncode == 0, f"the test machine can reach the phone's port ({fwd.stderr.strip()[:200]})"):
        return
    try:
        home = tempfile.mkdtemp(prefix="atom-desktop-")
        code_file = os.path.join(home, "code.txt")
        t0 = time.time()
        # 10.0.2.99 is on the emulator's network, and nothing answers there.
        p, out = desktop(home, "pair", "--host", "10.0.2.99", "--phone-at", "127.0.0.1:47111", "--code-out", code_file,
                         "--no", "--run", "notifications_current {}")
        if not res.check(wait_for_text(code_file, "atom-link:1?", 90), "the computer app showed a pairing code"):
            p.kill()
            res.notes.append(open(out).read()[-1500:])
            return
        paired = call("linked_pair", open(code_file).read().strip(), _timeout=150)
        res.notes.append(f"pair: {paired} ({time.time() - t0:.0f} s from start)")
        res.check(paired.startswith("paired"), f"the phone paired although it could not reach the computer ({paired})")
        try:
            p.wait(timeout=300)
        except subprocess.TimeoutExpired:
            p.kill()
        text = open(out).read()
        res.notes.append(text[-1500:])
        res.notes.append(f"state: {call('linked_state')}")
        res.check("Paired with" in text, "the computer saw the phone pair")
        res.check("Connected to" in text, "after pairing the computer reached the phone again by itself")
        res.check("RESULT notifications_current OK" in text, "the computer read the phone's notifications over that link")
        res.notes.append(f"session: {time.time() - t0:.0f} s")
    finally:
        subprocess.run(["adb", "forward", "--remove", "tcp:47111"], capture_output=True, timeout=30)
        call("linked_clear")

def s_cosmos_ai(res):
    """ck. ATOM's AI for other apps, through the real service: an app that has not been allowed is asked about in ATOM;
    "Don't allow" refuses it, "Allow" lets it ask a question about a note it sends and get an answer naming the note;
    the Activity list shows the call (never its text); switched off in the list, the app is refused again."""
    call("cosmos_self", json.dumps({"op": "clear"}))
    info = cosmos({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"v": 1}})
    res.notes.append(f"initialize: {json.dumps(info)[:200]}")
    res.check(((info.get("result") or {}).get("serverInfo") or {}).get("name") == "atom", "the service answers initialize as atom")
    first = cosmos_generate()
    res.notes.append(f"before any decision: {json.dumps(first)[:240]}")
    if not res.check(cosmos_code(first) == -32003, "an app not yet allowed must wait for the person (approval_required)"):
        return

    # Refused first.
    link_dialog("atom.app.action.ALLOW_AI_FOR_APP")
    shot(f"{res.key}_ask")
    title = find(r"use ATOM.s AI\?$")
    res.check(title is not None, "ATOM asks whether the app may use its AI")
    if not res.check(tap(r"^Don.t allow$", wait=2), "Don't allow tapped"):
        return
    refused = cosmos_generate()
    res.check(cosmos_code(refused) == -32002, f"refused app gets not_allowed ({cosmos_code(refused)})")

    # Asked again from scratch, then allowed.
    call("cosmos_self", json.dumps({"op": "clear"}))
    res.check(cosmos_code(cosmos_generate()) == -32003, "after forgetting, the app must wait for the person again")
    link_dialog("atom.app.action.ALLOW_AI_FOR_APP")
    if not res.check(tap(r"^Allow$", wait=2), "Allow tapped"):
        shot(f"{res.key}_no_allow")
        return
    t0 = time.time()
    answer_reply = cosmos_generate()
    took = time.time() - t0
    res.notes.append(f"answer in {took:.0f} s: {json.dumps(answer_reply)[:400]}")
    result = answer_reply.get("result") or {}
    content = result.get("structuredContent") or result.get("content") or result
    if isinstance(content, list):
        content = next((c for c in content if isinstance(c, dict)), {})
    text = str(content.get("text") or "")
    if not res.check(bool(text) and "error" not in answer_reply, "the allowed app gets an answer"):
        return
    res.check(bool(re.search(r"9[:.]40|friday|\bfri\b", text, re.I)), f"the answer comes from the note it sent ({text[:120]!r})")
    res.notes.append(f"citations: {content.get('citations')}")

    rows = cosmos_log()
    res.notes.append(f"log: {json.dumps(rows)[:400]}")
    newest = rows[0] if rows else {}
    res.check(newest.get("pkg") == PKG and newest.get("result") == "ok" and newest.get("items") == 1,
              "the call is logged: the app, ok, one item")
    res.check(all("Flight" not in json.dumps(r) and "9:40" not in json.dumps(r) for r in rows), "the log keeps no text of the request or answer")

    # The Activity list in ATOM, then the app switched off there.
    link_dialog("atom.app.action.MANAGE_AI_FOR_APPS")
    shot(f"{res.key}_manage")
    if res.check(tap(r"^Activity$", wait=2), "Activity opened from Apps that use ATOM's AI"):
        shot(f"{res.key}_activity")
        res.check(find(r"answer · ok · 1 items") is not None, "Activity shows the answered call with its size")
        tap(r"^Done$", wait=2)
    link_dialog("atom.app.action.MANAGE_AI_FOR_APPS")
    row = find(r"^ATOM")
    if res.check(row is not None, "the allowed app is listed with a switch"):
        tap_bounds(row)
        time.sleep(1.5)
        tap(r"^Done$", wait=2)
        off = cosmos_generate()
        res.check(cosmos_code(off) == -32013, f"switched off in ATOM, the app is refused (user_disabled, got {cosmos_code(off)})")
    call("cosmos_self", json.dumps({"op": "clear"}))


# The published Engram, or Engram's debug build when the workflow built it on this machine (input engram=debug).
ENGRAM_PKG = os.environ.get("E2E_ENGRAM_PKG", "").strip() or "io.github.namanwtf.engram"


def engram_tool(name, args):
    return call("run_tool", json.dumps({"name": name, "args": args}))


def engram_agent(name, arguments):
    """One worker call to ATOM sent the way Engram sends it (as the app of the suite), through the debug hook; the
    tool's answer (structuredContent), or the whole reply when it is an error."""
    import base64

    request = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"v": 1, "name": name, "arguments": arguments}}
    out = call("engram_agent", json.dumps(request))
    try:
        reply = json.loads(base64.b64decode(out).decode())
    except Exception:  # an "error: ..." line from the hook, or a crash
        return {"raw": out}
    return (reply.get("result") or {}).get("structuredContent") or reply


def s_engram_birthday(res):
    """en. A birthday nudge from Engram, end to end on the phone: agent.prepare writes a short wish for Sam, agent.prepared
    gives it, the person taps Send in Engram (agent.act with that draft, confirmed), and ATOM sends exactly that text to
    Sam's number without asking again; a second tap gets the same task, and agent.status ends in done."""
    if not sms_app():
        res.skip("no app on this emulator opens smsto: links")
        return
    nid = f"n_e2e_bday_{int(time.time())}"
    work = {"id": nid, "kind": "birthday", "title": "Sam's birthday", "instruction": "Write a short birthday wish for the person.",
            "signal": {"kind": "birthday", "title": "Sam's birthday", "allDay": True,
                       "people": [{"name": "Sam", "phone": SMS_TO, "app": "SMS"}]}}
    t0 = time.time()
    prep = engram_agent("agent.prepare", dict(work, privacy="allow_cloud"))
    pid = prep.get("preparedId")
    if not res.check(bool(pid), f"agent.prepare gave a preparation ({json.dumps(prep)[:200]})"):
        return
    view = {}
    end = time.time() + PACE.scale(240)
    while time.time() < end:
        view = engram_agent("agent.prepared", {"preparedId": pid})
        if view.get("status") != "pending":
            break
        time.sleep(3)
    draft = view.get("draft") or ""
    took = time.time() - t0
    log(f"  prepared in {took:.0f}s: {view.get('status')} {draft[:240]!r}")
    res.notes.append(f"prepared in {took:.0f}s ({view.get('status')}): {draft[:160]}")
    if not res.check(view.get("status") == "ready" and bool(draft), f"the wish was prepared ({json.dumps(view)[:200]})"):
        return
    res.check(len(draft.split()) <= 60, f"the wish is short ({len(draft.split())} words)")
    res.check("[" not in draft and "]" not in draft, "no placeholder is left in the wish")
    res.check(view.get("action") == "send", f"the wish is marked as a message to send (action {view.get('action')!r})")
    res.check("http" not in draft and "**" not in draft, "the wish is plain text, without links or markup")
    again = engram_agent("agent.prepare", dict(work, privacy="allow_cloud"))
    res.check(again.get("preparedId") == pid, "the same nudge asked again gets the same preparation")

    sh("input keyevent KEYCODE_HOME")
    needle = " ".join(draft.split())[:40]
    before = len(sent_sms(needle))
    act = dict(work, preparedId=pid, draft=draft, confirmed=True)
    t1 = time.time()
    acted = engram_agent("agent.act", act)
    tid = acted.get("taskId")
    log(f"  agent.act: {json.dumps(acted)[:300]}")
    if not res.check(acted.get("status") == "started" and bool(tid), "agent.act started the task"):
        return
    res.check("sending your message to Sam" in (acted.get("message") or ""), f"the answer says what happens now: {acted.get('message')}")
    twice = engram_agent("agent.act", act)
    res.check(twice.get("status") == "started" and twice.get("taskId") == tid, f"a second tap gets the same task ({json.dumps(twice)[:200]})")
    status = {}
    end = time.time() + PACE.scale(480)
    while time.time() < end:
        status = engram_agent("agent.status", {"taskId": tid})
        if status.get("status") in ("done", "failed", "cancelled", "unknown", "waiting_for_approval"):
            break
        time.sleep(5)
    took = time.time() - t1
    log(f"  task in {took:.0f}s: {json.dumps(status)[:300]}")
    res.notes.append(f"task in {took:.0f}s: {status.get('status')}: {(status.get('message') or '')[:160]}")
    if status.get("status") == "waiting_for_approval":
        call("deny")
    res.check(status.get("status") != "waiting_for_approval", "no approval was asked: the tap in Engram was the approval")
    res.check(status.get("status") == "done", "agent.status ends in done")
    time.sleep(2)
    shot(f"e2e_{res.key}_sent")
    sent = sent_sms(needle)
    log(f"  sent SMS with the wish: {sent[:2]}")
    res.check(len(sent) > before, "the wish is in the phone's sent SMS")
    whole = " ".join(draft.split())
    res.check(any(whole in " ".join(r.split()) and SMS_TO in r for r in sent), "exactly the text shown, to Sam's number")


def s_engram_link(res):
    """eg. ATOM and Engram on one phone, with Engram's published app (or its debug build, built with ATOM's on this
    machine so both carry the same debug key): without Engram ATOM offers no Engram tools; with
    it installed (not set up yet) ATOM finds it, checks its signing key, binds it and asks, and Engram's answer that it
    is locked comes back in plain words. Proves discovery, the key check, the link and the answer format end to end."""
    apk = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "engram.apk")
    if sh(f"pm path {ENGRAM_PKG}").strip():
        adb("uninstall", ENGRAM_PKG, timeout=120)
    absent = engram_tool("engram_search", {"query": "flight"})
    res.notes.append(f"without Engram: {absent[:200]}")
    res.check(absent.startswith("no tool"), "without Engram, ATOM offers no Engram tools")
    if not os.path.exists(apk):
        res.skip("Engram's app could not be downloaded for this run")
        return
    adb("install", "-r", apk, timeout=180)
    if not res.check(bool(sh(f"pm path {ENGRAM_PKG}").strip()), "Engram is installed"):
        return
    time.sleep(2)
    found = engram_tool("engram_search", {"query": "flight"})
    res.notes.append(f"search: {found[:300]}")
    res.check(not found.startswith("no tool"), "with Engram installed, ATOM offers its tools")
    res.check("could not be reached" not in found and "not installed" not in found.lower(), "ATOM reached Engram over the link")
    res.check(found.startswith("error: ") and "Engram is locked" in found, "Engram's locked answer comes back in plain words")
    soon = engram_tool("engram_upcoming", {"days": 7})
    res.notes.append(f"upcoming: {soon[:200]}")
    res.check(soon.startswith("error: ") and "Engram" in soon, f"what is coming up gets Engram's answer too ({soon[:80]!r})")
    got = engram_tool("engram_get", {"id": "missing"})
    res.notes.append(f"get: {got[:200]}")
    res.check(got.startswith("error: ") and "Engram" in got, f"opening an item gets Engram's answer too ({got[:80]!r})")
    saved = engram_tool("engram_save", {"text": "E2E check: flight IndiGo 6E-512 on Friday at 9:40"})
    res.notes.append(f"save: {saved[:200]}")
    res.check(saved.startswith("error: ") and "Engram" in saved, "saving before Engram is set up is refused by Engram, not lost silently")
    adb("uninstall", ENGRAM_PKG, timeout=120)


ENGRAM_DEBUG_ACTION = "io.github.namanwtf.engram.debug.action."


def engram_debug(action, extra=""):
    """One of Engram's debug-only test hooks (its debug build alone has the receiver); the broadcast's answer line."""
    # -f 0x20 (FLAG_INCLUDE_STOPPED_PACKAGES): a freshly installed app is "stopped" until it is first opened, and
    # Android delivers it no broadcast without this flag.
    out = sh(f"am broadcast -f 0x20 -p {ENGRAM_PKG} -a {ENGRAM_DEBUG_ACTION}{action} {extra}")
    log(f"  Engram {action}: {' | '.join(out.strip().splitlines())[-300:]}")
    return out


def engram_notifications():
    """The title and text of each notification Engram has posted (it keeps names off the lock screen, so its words
    are matched by the app that posted them, not by the event's title)."""
    out = sh("dumpsys notification --noredact")
    found = []
    for block in out.split("NotificationRecord(")[1:]:
        if f"pkg={ENGRAM_PKG} " not in block.split("\n", 1)[0] + " ":
            continue
        words = re.findall(r"android\.(?:title|text|bigText)=(?:String|SpannableString) \(([^)]*)\)", block)
        if words:
            found.append(words)
    return found


def tap_engram_nudge(texts):
    """Opens the shade and taps Engram's reminder by one of its words; False when it is not there."""
    sh("cmd statusbar expand-notifications")
    time.sleep(3)
    target = None
    for t in texts:
        target = find("^" + re.escape(t[:40]))
        if target is not None:
            break
    if target is None:
        sh("cmd statusbar collapse")
        return False
    tap_bounds(target)
    time.sleep(5)
    return True


def s_engram_nudge_tap(res):
    """ej. The two apps together, as a person uses them: Engram's debug build (built here with ATOM's debug key) has a
    dinner with Asha in two hours and posts its reminder; tapping it opens Engram, which asks ATOM for a brief
    (agent.prepare, then agent.prepared) and shows it. ATOM asks the person once whether Engram may use it. Optional: it
    runs only with engram=debug and follows Engram's main branch."""
    apk = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "engram.apk")
    if not ENGRAM_PKG.endswith(".debug") or not os.path.exists(apk):
        res.skip("needs Engram's debug build (run with engram=debug)")
        return
    adb("install", "-r", apk, timeout=180)
    if not res.check(bool(sh(f"pm path {ENGRAM_PKG}").strip()), "Engram's debug build is installed"):
        return
    sh(f"pm grant {ENGRAM_PKG} android.permission.POST_NOTIFICATIONS")
    call("cosmos_self", json.dumps({"op": "clear"}))
    title = "Dinner with Asha"
    # One broadcast, run in order on one thread in Engram: open the memory, add the event, run the reminders.
    engram_debug("PREP_AND_RUN", f'--es title "{title}" --es person "Asha" --el in_min 120')
    posted = []
    end = time.time() + 30
    while time.time() < end and not posted:
        posted = engram_notifications()
        time.sleep(2)
    res.notes.append(f"Engram's notifications {posted!r}")
    log(f"  Engram's notifications: {posted!r}")
    if not posted:
        pid = sh(f"pidof {ENGRAM_PKG}").strip()
        log("  NudgeDebug: " + " | ".join(sh("logcat -d -s NudgeDebug:*").strip().splitlines()[-10:]) + f" (pid {pid or 'none'})")
    if not res.check(bool(posted), f"Engram posted its reminder for {title}"):
        return
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    seen = len(cosmos_log())
    if not res.check(tap_engram_nudge(posted[0]), f"the reminder is in the shade and tapped ({posted[0]!r})"):
        shot(f"e2e_{res.key}_shade")
        return
    top = resumed_activity()
    res.check(ENGRAM_PKG in top, f"tapping it opens Engram ({top[:120]})")

    def since():
        now = cosmos_log()
        return [r for r in now[:max(0, len(now) - seen)] if r.get("pkg") == ENGRAM_PKG]

    def settle(limit):
        """Waits until Engram's screen has moved on from Getting it ready; the calls ATOM logged and the screen."""
        rows, shown = [], []
        end = time.time() + limit
        while time.time() < end:
            rows, shown = since(), on_screen()
            if not any(re.search(r"Getting it ready", x) for x in shown) and (rows or find(r"^Open Atom$|^Try again$|^Allow online AI$")):
                break
            time.sleep(4)
        return rows, shown

    t0 = time.time()
    rows, shown = settle(PACE.scale(120))
    shot(f"e2e_{res.key}_first")
    res.notes.append(f"first tap after {time.time() - t0:.0f}s: ATOM log {json.dumps(rows)[:300]}; Engram shows {shown[:12]!r}")
    # The first time, ATOM checks with the person: Engram says so and offers Open Atom, as a person sees it.
    if find(r"^Open Atom$"):
        for _ in range(5):  # ATOM's log can lag the screen by a moment on a slow machine
            if any(r.get("result") == "approval_required" for r in rows):
                break
            time.sleep(2)
            rows = since()
        res.check(any(r.get("result") == "approval_required" for r in rows), "ATOM answered Engram's first call: the person must allow it once")
        tap(r"^Open Atom$", wait=4)
        shot(f"e2e_{res.key}_ask")
        top = resumed_activity()
        if not res.check(PKG in top, f"Open Atom in Engram opens ATOM's question ({top[:120]})"):
            starts = [l for l in sh("logcat -d -t 300").splitlines() if re.search(r"ALLOW_AI_FOR_APP|START u0|ActivityNotFound|SecurityException", l)]
            log("  after Open Atom:\n" + "\n".join("    " + l[:240] for l in starts[-15:]))
            res.notes.append(f"after Open Atom: {starts[-6:]!r}")
            # Carry on as a person would: open ATOM's question from ATOM itself.
            link_dialog("atom.app.action.ALLOW_AI_FOR_APP")
        if not res.check(tap(r"^Allow$", wait=3), "ATOM asked whether Engram may use it, and Allow was tapped"):
            return
        if not find(r"^Try again$"):
            sh(f"am start -n {ENGRAM_PKG}/io.github.namanwtf.engram.MainActivity")
            time.sleep(3)
        seen = len(cosmos_log())
        if not res.check(tap(r"^Try again$", wait=2), "back in Engram, Try again tapped"):
            shot(f"e2e_{res.key}_no_retry")
            return
        t0 = time.time()
        rows, shown = settle(PACE.scale(240))
    # No on-device model on this phone: ATOM refuses work that must stay on it (cloud_refused) and Engram asks the
    # person, once, whether ATOM may use its online model; Engram prepares again only after its own owner check.
    if find(r"^Allow online AI$"):
        res.notes.append(f"before Allow online AI: ATOM log {json.dumps(rows)[:300]}; Engram shows {shown[:12]!r}")
        res.check(any(r.get("task") == "prepare" and "cloud_refused" in str(r.get("result")) for r in rows),
                  "ATOM refused the on-device-only preparation at once (cloud_refused)")
        seen = len(cosmos_log())
        if not res.check(tap(r"^Allow online AI$", wait=3), "Engram asked whether ATOM may use its online AI, and Allow online AI was tapped"):
            return
        shot(f"e2e_{res.key}_online")
        # Engram's owner check; on this emulator (no screen lock) it should pass without a prompt.
        after = on_screen()
        if any(re.search(r"PIN|password|pattern|fingerprint|Verify|Confirm", x, re.I) for x in after):
            log(f"  owner check shown: {after[:12]!r}")
            res.notes.append(f"owner check shown: {after[:12]!r}")
        t0 = time.time()
        rows, shown = settle(PACE.scale(300))
    took = time.time() - t0
    shot(f"e2e_{res.key}_brief")
    res.notes.append(f"brief after {took:.0f}s: ATOM log {json.dumps(rows)[:300]}; Engram shows {shown[:12]!r}")
    log(f"  brief after {took:.0f}s: {json.dumps(rows)[:300]}; {shown[:12]!r}")
    log(f"  ATOM's whole log: {json.dumps(cosmos_log()[:8])[:900]}")
    log("  Engram's link log: " + " | ".join(l[:200] for l in sh("logcat -d -t 400").splitlines()
                                             if re.search(r"Cosmos|AgentClient|NudgeAgent|LinkClient|engram.*prepare", l, re.I))[-1500:])
    res.check(any(r.get("task") == "prepare" and r.get("result") == "ok" for r in rows), "ATOM got Engram's agent.prepare and answered ok")
    res.check(any(r.get("task") == "prepared" and r.get("result") == "ok" for r in rows), "and agent.prepared, answered ok")
    res.check(not any(re.search(r"Getting it ready", s) for s in shown), "Engram's screen moved on from Getting it ready")
    res.check(not any(re.search(r"needs your OK|went wrong|could not", s, re.I) for s in shown), "Engram shows no refusal or error")
    res.check(any(re.search(r"Asha|dinner", s, re.I) for s in shown), f"Engram shows the brief about Asha ({shown[:8]!r})")
    adb("uninstall", ENGRAM_PKG, timeout=120)


def bubble_visible():
    """Whether the bubble's window is on screen: None without the window, else True or False. A hidden bubble keeps its
    window with its view set invisible, so the window's view visibility is read, not just its frame."""
    out = sh("dumpsys window windows")
    for block in out.split("Window #"):
        head = block.splitlines()[0] if block.splitlines() else ""
        if re.search(r"\bAtomBubble\}", head):
            m = re.search(r"mViewVisibility=0x([0-9a-f]+)", block)
            if m:
                return int(m.group(1), 16) == 0
            return "isVisible=true" in block or "mHasSurface=true" in block
    return None


def s_bubble_in_app(res):
    """bh. The floating bubble steps aside while ATOM itself is on screen (it covered ATOM's own buttons), and comes
    back at the same place when ATOM leaves the screen."""
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    launch("overlay/settings", wait=3)
    if switch_checked("Floating bubble") is False:
        tap("^Floating bubble$", wait=2)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(3)
    before = bubble_bounds()
    if not res.check(before is not None and bubble_visible() is True, "bubble shown on the home screen"):
        return
    launch(None, wait=4)
    shot(f"{res.key}_in_atom")
    res.check(bubble_visible() is False, f"bubble hidden while ATOM is on screen ({bubble_visible()})")
    launch("general/about", wait=3)
    res.check(bubble_visible() is False, "still hidden on another ATOM screen")
    sh("input keyevent KEYCODE_HOME")
    time.sleep(3)
    shot(f"{res.key}_home")
    after = bubble_bounds()
    res.check(bubble_visible() is True, "bubble back on the home screen")
    res.check(after == before, f"at the same place ({before} -> {after})")


SCENARIOS = [
    # Ordered so the Linux install (queued at setup) has time to finish before the terminal task.
    ("g", "Character: open Lumen", s_character),
    # Not scored: reads Atom's first request once, so the scenarios after it reuse the server's prompt cache.
    ("0", "Warm-up: prompt cache (not scored)", s_warm_up, False),
    ("c", "Phone control: Do Not Disturb", s_dnd),
    ("d", "Context: last notification", s_notification),
    ("e", "Scheduling: daily reminder", s_schedule),
    ("b", "Agent browser: example.com", s_browser),
    ("o", "Agent browser: open, read and summarize", s_browser_read),
    ("a", "Vibe coding: hello.py in the terminal", s_vibe),
    ("f", "Stop mid-task", s_stop),
    ("h", "Bubble mini chat", s_bubble),
    # Checks that the battery fixes (#22) did not switch features off. i needs the task from e; l reboots, so it
    # comes last.
    ("i", "Automations: boot receiver on while a task exists", s_receiver),
    ("j", "Notification history keeps ordinary notifications", s_notification_history),
    ("q", "Hey Atom models: every stage loads and runs on silence", s_wake_models),
    ("yv", "Hey ATOM: taught your voice, it hears you and not videos", s_your_voice),
    ("k", "Hey Atom: off with the screen off, while charging only if chosen; pause for an hour", s_hey_atom_charging),
    ("mc", "Privacy: no microphone while Hey ATOM is off", s_mic_off),
    ("bt", "Battery: ATOM in the background, measured", s_battery),
    ("r", "Hey ATOM overlay: listens, runs in place with the screen, result stays until closed", s_hey_atom_overlay),
    ("s", "Hey ATOM chat bar: typed command runs in place, follow-up continues the conversation", s_hey_atom_type),
    # The owner's question: does a run survive the screen turning off mid-task?
    ("m", "Screen off mid-task: a shell task finishes", s_screen_off_background),
    ("n", "Screen off mid-task: a screen task waits for unlock, then finishes", s_screen_off_ui),
    # Verify and recover (debug fault hook: dropped taps).
    ("v1", "Verify and recover: a dropped tap is retried another way, then checked", s_verify_recover),
    ("v2", "Verify: when no tap lands, the answer says what it could not confirm", s_verify_unconfirmed),
    ("p1", "Show where ATOM taps: the pointer is aimed before each tap, then stops", s_tap_pointer),
    ("gd", "Show me how: a ring on the element, the user's own tap ends the step, speaking stops it", s_guide),
    # Optional: whether the small test model rings the right element is its own choice.
    ("gm", "Show me how to turn on dark mode: ATOM points, the user taps", s_guide_model, False),
    # Optional: a small model may not manage a whole site; a failure is reported but does not fail the job.
    ("p", "Make a website: one page that says hello", s_site, False),
    # Pro-user day: phone turned, app killed, stopped and continued, offline, alarms, updates, permissions denied,
    # the "Hey ATOM" panel closed mid-run, a long chat.
    ("t", "Rotation and dark mode: draft kept, a running task finishes", s_rotate_theme),
    ("u", "Killed mid-task and reopened: saved, marked interrupted, not re-run, continues", s_kill_reopen),
    ("v", "Stop from the chat, then carry on in the same conversation", s_stop_continue),
    ("w", "Offline: a plain error, About says no connection, works again online", s_offline),
    ("x", "Alarm at 7:30 and a 5-minute timer", s_alarm_timer),
    ("y", "About: ATOM, update check answers twice and survives rotation", s_update_check),
    ("z", "Permissions denied: no accessibility, no notifications", s_permissions_denied),
    ("za", "Hey ATOM: Back keeps the run, X stops it, screen off closes the result", s_hey_close_midrun),
    ("zb", "Long chat: five typed turns, recalls the first, survives a kill", s_long_conversation),
    ("zc", "Deny an approval: the command does not run, the run ends", s_deny_approval),
    ("zd", "Share or select text into ATOM: composer prefilled, sending runs it; another app's prompt only fills it", s_share_text),
    ("ze", "Memory across conversations: remembered, recalled in a new chat", s_memory),
    ("zf", "Background result notification opens its conversation", s_result_notification),
    ("zg", "Approval in the background: Open to review, Allow in ATOM", s_approve_from_shade),
    ("zh", "Message typed while a task runs is queued and runs next", s_queue_message),
    ("zi", "Two tasks at once in two conversations", s_parallel),
    ("zj", "Scheduled task screen: Run now, pause, delete", s_scheduled_ui),
    ("zk", "Character chat: Lumen greets and replies", s_character_chat),
    ("zl", "Conversation list: search, rename, delete", s_drawer_manage),
    ("zm", "Theme setting: Dark kept across a kill and a rotation", s_theme_setting),
    ("zn", "Stopped mid-task: the chat ends with a summary of the steps", s_stop_summary),
    ("sm", "Smart model: easy prompt on the light model, hard prompt on the strong one", s_smart_routing),
    # Optional until the emulator image's SMS app is known to start without a first-run screen in the way.
    ("zo", "Text a number: send_message taps Send itself, no approval, the SMS is sent", s_send_message, False),
    ("zp", "Today: a new chat notification shows under Messages waiting", s_today),
    ("zv", "Today: a booking is offered for the calendar, a request in a chat gets a reminder", s_today_bookings),
    ("zw", "App rules: a never-use app is not looked at on screen or in recent apps", s_app_rules_recents, True),
    # Optional until the emulator image's phone app is known to start without a first-run screen in the way.
    ("zq", "Call a number: phone_call taps Call itself, no approval, the call starts", s_phone_call, False),
    # Optional: a picture message on an emulator with no mobile data may stop at the SMS app's own screen.
    ("zr", "Send a photo: send_file shares it with the SMS app and taps Send itself", s_send_file, False),
    ("zs", "Hidden screen with Shizuku: Settings runs and is read off screen, the main screen stays", s_shizuku_background, False),
    ("zt", "Take photo from the + menu: the camera opens, the photo comes back attached", s_chat_camera, False),
    ("zu", "Today across apps: work app and mail listed, the model writes what needs you", s_today_apps, True),
    ("zx", "Read text in pictures: switched on, a picture's words read on the phone with their place", s_picture_text, True),
    ("r2", "Learned steps replayed: the same request runs the steps that worked, without the model for each", s_learned_replay, True),
    ("r3", "Muscle memory: a request of the same shape runs the learned steps with the new word filled in", s_learned_blank, True),
    ("zy", "Learned steps: each one shows in Settings and can be forgotten alone", s_learned_steps, True),
    ("hn", "ATOM in Hindi: Settings in Devanagari, back to English after", s_hindi, True),
    ("lg", "ATOM in Spanish, Portuguese, Chinese, Arabic and Indonesian: Settings in each, back to English after", s_languages, True),
    ("rs", "Shared steps: share a routine, add one after seeing every step, refuse odd steps", s_shared_routine, True),
    ("zz", "Spoken phone task at the quick pace: actions return the screen, the task is done and timed", s_spoken_quick, True),
    ("ck", "AI for other apps: asked in ATOM, refused, allowed, answered from the note sent, logged, switched off", s_cosmos_ai, True),
    ("st", "No AI chosen yet: the home chat offers On this phone and Online AI, and Online AI says what to do", s_start_here, True),
    ("eg", "Engram on the same phone: found, key checked, linked, its locked answer in plain words", s_engram_link, True),
    ("ld", "Linked devices: a computer pairs by its code, reads notifications, is refused what is off, comes back after a restart", s_linked_devices, True),
    ("lb", "Linked devices the other way: the phone cannot reach the computer, so the computer dials the phone; they pair and link", s_linked_dial_back, True),
    ("lc", "The phone uses the linked computer: lists and reads its files, runs a terminal command only after Yes, refused outside its folders and what is off", s_linked_computer, True),
    # Optional: depends on the small model choosing the computer tools.
    ("lm", "A plain request on the phone reads a file on the linked computer and answers with what it says", s_linked_computer_task, False),
    # Optional: needs Engram's debug build (engram=debug) and follows Engram's main branch.
    ("ej", "ATOM and Engram together: Engram's reminder tapped, ATOM asked once, its brief shown in Engram", s_engram_nudge_tap, False),
    ("en", "Engram's birthday nudge: a short wish prepared, sent exactly as shown on one tap, the same task on a second tap", s_engram_birthday, True),
    ("bh", "Floating bubble steps aside while ATOM is on screen and comes back at the same place", s_bubble_in_app, True),
    ("l", "Reboot: receiver, boot start and alarm survive", s_reboot),
]


# ------------------------------------------------------------------ real apps (E2E_SUITE=apps)
#
# Tasks in ordinary open-source apps installed for this suite (and the phone's own Settings), not in ATOM. They
# measure how often a task in someone else's app gets done and how long it takes; they never block a release
# (optional), and run only when asked for (E2E_SUITE=apps, or by key in E2E_ONLY).

NOTES_PKG = "org.fossify.notes"
APPS_DIR = os.environ.get("E2E_APPS_DIR", "")


def install_suite_apps():
    """Installs every APK in E2E_APPS_DIR (downloaded by the workflow), with its permissions granted."""
    if not APPS_DIR or not os.path.isdir(APPS_DIR):
        log("  real apps: no APK folder, nothing installed")
        return
    for name in sorted(os.listdir(APPS_DIR)):
        if name.endswith(".apk"):
            out = adb("install", "-r", "-g", os.path.join(APPS_DIR, name), timeout=180).decode(errors="replace").strip()
            log(f"  real apps: installed {name}: {out[-80:]}")
    # Apps that work on files by path ask for all-files access on first start; granted up front, as a user would.
    for pkg in STORAGE_APPS:
        storage_access(pkg)
    if os.environ.get("E2E_ONE_APP_EACH", "") == "1":
        one_app_each()


# The emulator image ships Google's Clock and Calendar next to the open-source ones the tasks check. A phone has one
# of each, so for the benchmark the extra ones are switched off: what ATOM opens, and where the clock's and the
# calendar's own intents go, is then the app the task reads back.
DUPLICATE_APPS = ("com.google.android.deskclock", "com.android.deskclock", "com.google.android.calendar")


def one_app_each():
    for pkg in DUPLICATE_APPS:
        if installed(pkg):
            out = sh(f"pm disable-user --user 0 {pkg}").strip()
            log(f"  real apps: one app each, {pkg}: {out[-60:]}")
    # Moving or finding the user's files needs all-files access, which a user asking for it would allow.
    sh(f"appops set --uid {PKG} MANAGE_EXTERNAL_STORAGE allow")


def installed(pkg):
    return f"package:{pkg}" in sh(f"pm list packages {pkg}")


def screen_words():
    """Every text and description on screen, lowercased, in one string."""
    return " ".join(f"{t} {d}" for _, t, d, _ in ui_nodes()).lower()


def note_titled(nodes, title):
    """A note named [title] in the Notes app: a tab or title that reads exactly that, not words typed into a note's
    text (which is an EditText)."""
    return any((t or "").strip().lower() == title and "EditText" not in c for c, t, _, _ in nodes)


def checklist_items(nodes):
    """The words on screen outside any text field: a checklist's items are rows of their own, while words typed into
    a plain note sit in its EditText."""
    return " ".join(f"{t} {d}" for c, t, d, _ in nodes if "EditText" not in c).lower()


def reopen(pkg, wait=5):
    """The app started fresh, as the user would open it to look."""
    sh(f"am force-stop {pkg}")
    sh(f"monkey -p {pkg} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
    time.sleep(wait)


def app_task(res, pkg, prompt, timeout=900):
    """Runs [prompt] from the home screen; None when [pkg] is missing (skipped) or no run started."""
    if pkg and not installed(pkg):
        res.skip(f"{pkg} is not installed here")
        return None
    sh("input keyevent KEYCODE_HOME")
    run = agent_task(res, prompt, timeout, must_finish=False)
    if run is not None:
        res.notes.append(f"steps: {len(run.get('toolCalls', []))} tool calls: {', '.join(res.tools[:40])}")
    return run


def s_app_note(res):
    """ra (real app). A new note with a title and text in the Notes app, then seen there after reopening it."""
    run = app_task(res, NOTES_PKG, "Open the Notes app and make a new note called Groceries with the text milk, eggs and bread.")
    if run is None:
        return
    reopen(NOTES_PKG)
    shot(f"e2e_{res.key}_after")
    nodes = ui_nodes()
    words = " ".join(f"{t} {d}" for _, t, d, _ in nodes).lower()
    res.check(note_titled(nodes, "groceries"), "a note called Groceries is in the Notes app")
    res.check("milk" in words and "bread" in words, "the note holds milk, eggs and bread")


def s_app_checklist(res):
    """rb (real app). A checklist with two items in the Notes app: a note type picked in a dialog, items added one by one."""
    run = app_task(res, NOTES_PKG, "Open the Notes app and make a checklist called Packing with two items: passport and charger.")
    if run is None:
        return
    reopen(NOTES_PKG)
    shot(f"e2e_{res.key}_after")
    nodes = ui_nodes()
    items = checklist_items(nodes)
    res.check(note_titled(nodes, "packing"), "a note called Packing is in the Notes app")
    res.check("passport" in items and "charger" in items, "it lists passport and charger as checklist items")


def contact_rows():
    return sh("content query --uri content://com.android.contacts/data --projection data1:mimetype")


def s_app_contact(res):
    """rc (real app). A new contact with a name and number, found in the phone's contacts afterwards."""
    run = app_task(res, None, "Open the Contacts app and add a new contact named Ravi Kumar with the phone number 9876543210.")
    if run is None:
        return
    shot(f"e2e_{res.key}_after")
    rows = contact_rows()
    digits = [re.sub(r"\D", "", line) for line in rows.splitlines()]
    res.check(any("9876543210" in d for d in digits), "the number 9876543210 is saved in the phone's contacts")
    res.check("ravi kumar" in rows.lower(), "the name Ravi Kumar is saved with it")
    # Later tasks seed their own contacts; this one is not left behind for them.
    delete_contacts("Ravi Kumar")


# ---- benchmark tasks (b1..b32): everyday requests in real apps, each result read back from the phone itself.
#
# Every task seeds what it needs (contacts, texts, files, notes, events), runs one plain request, then checks the
# phone: content providers, settings, files, dumpsys, or the app's own database (read from a copy, as root). It
# never goes by ATOM's answer. What a task changed is put back afterwards, so the tasks do not depend on each other.

CLOCK_PKG = "org.fossify.clock"
CALENDAR_PKG = "org.fossify.calendar"
CONTACTS_PKG = "org.fossify.contacts"
MESSAGES_PKG = "org.fossify.messages"
PHONE_PKG = "org.fossify.phone"
GALLERY_PKG = "org.fossify.gallery"
FILES_PKG = "org.fossify.filemanager"
SETTINGS_PKG = "com.android.settings"
# Clock apps an image may ship besides the one installed for the suite; an alarm or timer may land in either.
OTHER_CLOCKS = ("com.android.deskclock", "com.google.android.deskclock")
# Apps that work on files by path and ask for all-files access on first start; granted up front, as a user would.
STORAGE_APPS = (GALLERY_PKG, FILES_PKG)
CONTACTS_URI = "content://com.android.contacts"
DB_COPY = "/data/local/tmp/e2e_db"
SMS_ROLE = "android.app.role.SMS"
DIALER_ROLE = "android.app.role.DIALER"


def storage_access(pkg):
    if pkg in STORAGE_APPS and installed(pkg):
        sh(f"appops set --uid {pkg} MANAGE_EXTERNAL_STORAGE allow")


def reset_app(pkg):
    """The app's own data wiped (pm clear), with the permissions it had granted again: as just installed."""
    if not installed(pkg):
        return
    granted = set(re.findall(r"(android\.permission\.[A-Z_]+): granted=true", sh(f"dumpsys package {pkg}", timeout=90)))
    sh(f"pm clear {pkg}")
    for perm in sorted(granted):
        sh(f"pm grant {pkg} {perm} >/dev/null 2>&1")
    storage_access(pkg)


def first_run(pkg, wait=6):
    """Opens the app once and closes it, so it has made its database and settings (a seed writes into them)."""
    reopen(pkg, wait)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    sh(f"am force-stop {pkg}")


def leave_app():
    """Home, so the app in front saves what it holds (most save when they leave the screen)."""
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)


def app_data_readable():
    """True when the runner can read another app's own database: adb is root and the image has sqlite3."""
    return sh("id -u").strip() == "0" and bool(sh("command -v sqlite3").strip())


def sql_text(s):
    return "'" + str(s).replace("'", "''") + "'"


def app_db(pkg, db, sql):
    """Rows (lists of strings) of [sql] run on a copy of the app's database [db]; None when it cannot be read.
    A copy, so the app's own files are never opened by another user."""
    if not app_data_readable():
        return None
    src = f"/data/data/{pkg}/databases/{db}"
    if "yes" not in sh(f"[ -f {src} ] && echo yes"):
        return None
    sh(f"rm -rf {DB_COPY}; mkdir -p {DB_COPY}; cp {src} {DB_COPY}/; [ -f {src}-wal ] && cp {src}-wal {DB_COPY}/")
    out = sh(f"sqlite3 -separator '|#|' {DB_COPY}/{db} {shlex.quote(sql)}")
    sh(f"rm -rf {DB_COPY}")
    if re.search(r"^(Error|Parse error)", out, re.M):
        log(f"  {pkg} {db}: {out.strip()[:200]}")
        return None
    return [line.split("|#|") for line in out.splitlines() if line.strip()]


def app_db_write(pkg, db, sql):
    """Runs [sql] on the app's own database with the app stopped, then gives every file there back to the app (its
    owner and SELinux label), so the app opens it as before. False when it cannot be done here."""
    if not app_data_readable():
        return False
    d = f"/data/data/{pkg}/databases"
    if "yes" not in sh(f"[ -f {d}/{db} ] && echo yes"):
        return False
    sh(f"am force-stop {pkg}")
    out = sh(f"sqlite3 {d}/{db} {shlex.quote(sql)}")
    owner = sh(f"stat -c %u:%g {d}").strip()
    label = (sh(f"ls -Zd {d}").split() or [""])[0]
    sh(f"chown {owner} {d}/*")
    if label.startswith("u:"):
        sh(f"chcon {label} {d}/*")
    if out.strip():
        log(f"  {pkg} {db} write: {out.strip()[:200]}")
    return not re.search(r"^(Error|Parse error)", out, re.M)


def ready(res, pkgs=(), app_data=False, sms=False, calls=False):
    """False (and the task skipped) when this phone lacks what the task or its check needs."""
    missing = [p for p in pkgs if not installed(p)]
    if missing:
        res.skip(f"{', '.join(missing)} is not installed here")
        return False
    if app_data and not app_data_readable():
        res.skip("the check reads the app's own database, which needs adb root and sqlite3 on this image")
        return False
    if sms and sms_rows() is None:
        res.skip("the phone's SMS store cannot be read here (needs adb root)")
        return False
    if calls and call_log() is None:
        res.skip("the phone's call log cannot be read here (needs adb root)")
        return False
    return True


def digits(s):
    return re.sub(r"\D", "", s or "")


def same_number(a, b):
    """The same phone number, written either way (a country code or punctuation in front)."""
    a, b = digits(a), digits(b)
    return bool(a) and bool(b) and (a.endswith(b) or b.endswith(a))


def device_now():
    """The phone's clock: (seconds since 1970, its UTC offset in seconds)."""
    out = sh("date +%s,%z").strip()
    m = re.match(r"(\d+),([+-])(\d\d)(\d\d)", out)
    if not m:
        return int(time.time()), 0
    off = (int(m.group(3)) * 3600 + int(m.group(4)) * 60) * (1 if m.group(2) == "+" else -1)
    return int(m.group(1)), off


def local_ts(day_offset, hour, minute=0):
    """Seconds since 1970 of [hour]:[minute] on the phone's local day [day_offset] days from today."""
    import calendar as cal

    now, off = device_now()
    d = datetime.datetime.fromtimestamp(now + off, datetime.timezone.utc).date() + datetime.timedelta(days=day_offset)
    return cal.timegm((d.year, d.month, d.day, hour, minute, 0)) - off


def day_of(ts, off):
    """(month, day) of [ts] on the phone's local calendar, and on the UTC one (all-day events are kept either way)."""
    local = datetime.datetime.fromtimestamp(ts + off, datetime.timezone.utc)
    utc = datetime.datetime.fromtimestamp(ts, datetime.timezone.utc)
    return {(local.month, local.day), (utc.month, utc.day)}


def png(width, height, rgb):
    """A plain one-colour PNG picture."""
    import struct
    import zlib

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    raw = b"".join(b"\x00" + bytes(rgb) * width for _ in range(height))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


def push_bytes(remote, data):
    """Puts a file on the phone's shared storage and tells the media store about it."""
    local = os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "atom_e2e_" + os.path.basename(remote))
    with open(local, "wb") as f:
        f.write(data)
    sh(f"mkdir -p {shlex.quote(os.path.dirname(remote))}")
    adb("push", local, remote, timeout=60)
    sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d {shlex.quote('file://' + remote)} >/dev/null 2>&1")


def exists(path):
    return "yes" in sh(f"[ -e {shlex.quote(path)} ] && echo yes")


def names_in(folder):
    """File names in a folder on the phone, lowercased."""
    return [n.strip().lower() for n in sh(f"ls -1 {shlex.quote(folder)} 2>/dev/null").splitlines() if n.strip()]


# Contacts: seeded through the phone's contacts provider; read from it (and from the Contacts app's private
# storage, where it may keep contacts the provider does not see).


def delete_contacts(*names):
    for name in names:
        where = f"display_name LIKE {sql_text('%' + name + '%')}"
        sh(f"content delete --uri {shlex.quote(CONTACTS_URI + '/raw_contacts?caller_is_syncadapter=true')} --where {shlex.quote(where)}")


def seed_contact(name, phone=None, email=None):
    """A contact in the phone's own storage, as one saved on the phone; any old one by that name removed first."""
    delete_contacts(name)
    sh(f"content insert --uri {CONTACTS_URI}/raw_contacts --bind aggregation_mode:i:3")
    out = sh(f"content query --uri {CONTACTS_URI}/raw_contacts --projection _id --sort {shlex.quote('_id DESC')}")
    m = re.search(r"_id=(\d+)", out)
    if not m:
        log(f"  contact {name}: not seeded ({out.strip()[:120]})")
        return None
    rid = m.group(1)
    rows = [("vnd.android.cursor.item/name", name, None)]
    if phone:
        rows.append(("vnd.android.cursor.item/phone_v2", phone, 2))
    if email:
        rows.append(("vnd.android.cursor.item/email_v2", email, 1))
    for mime, value, kind in rows:
        cmd = (f"content insert --uri {CONTACTS_URI}/data --bind raw_contact_id:i:{rid} --bind mimetype:s:{mime} "
               f"--bind {shlex.quote('data1:s:' + value)}")
        sh(cmd + (f" --bind data2:i:{kind}" if kind else ""))
    return rid


def contacts_now():
    """Every contact on the phone: a list of {"name", "phones" (digits), "emails", "starred"}."""
    people = {}
    for line in sh(f"content query --uri {CONTACTS_URI}/contacts --projection _id:display_name:starred").splitlines():
        m = re.search(r"_id=(\d+), display_name=(.*), starred=(\d+)\s*$", line)
        if m:
            people[m.group(1)] = {"name": m.group(2).strip(), "phones": [], "emails": [], "starred": m.group(3) == "1"}
    for line in sh(f"content query --uri {CONTACTS_URI}/data --projection contact_id:mimetype:data1").splitlines():
        m = re.search(r"contact_id=(\d+), mimetype=(\S+), data1=(.*)$", line)
        if m and m.group(1) in people:
            if m.group(2).endswith("/phone_v2"):
                people[m.group(1)]["phones"].append(digits(m.group(3)))
            elif m.group(2).endswith("/email_v2"):
                people[m.group(1)]["emails"].append(m.group(3).strip().lower())
    found = list(people.values())
    if installed(CONTACTS_PKG):
        rows = app_db(CONTACTS_PKG, "local_contacts.db", "SELECT first_name, surname, phone_numbers, emails, starred FROM contacts") or []
        for r in rows:
            if len(r) >= 5:
                found.append({"name": f"{r[0]} {r[1]}".strip(), "starred": r[4] == "1",
                              "phones": [digits(v) for v in re.findall(r'"value"\s*:\s*"([^"]*)"', r[2])],
                              "emails": [v.lower() for v in re.findall(r'"value"\s*:\s*"([^"]*)"', r[3])]})
    return found


def contacts_named(name):
    words = name.lower().split()
    return [c for c in contacts_now() if all(w in c["name"].lower() for w in words)]


def has_number(person, number):
    return any(same_number(p, number) for p in person["phones"])


# Texts and calls: read from the phone's SMS store and call log (root); incoming texts come from the emulator's modem.


def sms_rows():
    """Every text on the phone as {"type", "address", "body"} (1 received, 2 sent, 4 outbox, 6 queued); None when
    the SMS store cannot be read here."""
    out = sh("content query --uri content://sms --projection type:address:body")
    if re.search(r"Permission|Exception|Error", out) and "Row:" not in out:
        return None
    rows = []
    for line in out.splitlines():
        m = re.search(r"type=(\d+), address=(.*?), body=(.*)$", line)
        if m:
            rows.append({"type": int(m.group(1)), "address": m.group(2), "body": m.group(3)})
    return rows


def sent_texts(number):
    """Bodies of the texts that went (or are going) out to [number]."""
    return [r["body"] for r in (sms_rows() or []) if r["type"] in (2, 4, 6) and same_number(r["address"], number)]


def delete_texts(number):
    sh(f"content delete --uri content://sms --where {shlex.quote('address LIKE ' + sql_text('%' + number))}")


def receive_text(number, body, timeout=40):
    """A text from [number] arrives through the emulator's modem; True once the SMS app has stored it."""
    adb("emu", "sms", "send", number, body, timeout=30)
    end = time.time() + timeout
    while time.time() < end:
        time.sleep(3)
        if any(r["type"] == 1 and same_number(r["address"], number) and body[:20] in r["body"] for r in (sms_rows() or [])):
            return True
    return False


def role_holder(role):
    out = sh(f"cmd role get-role-holders {role}").strip()
    return "" if not out or " " in out else out.split(";")[0]


def hold_role(role, pkg):
    """Makes [pkg] the phone's default app for [role] (SMS, phone); returns the one before, to give it back."""
    before = role_holder(role)
    if before != pkg:
        sh(f"cmd role add-role-holder {role} {pkg}")
        time.sleep(2)
    return before


def give_back_role(role, pkg, before):
    if before and before != pkg:
        sh(f"cmd role add-role-holder {role} {before}")
    elif not before:
        sh(f"cmd role remove-role-holder {role} {pkg}")


def call_log():
    """Every call in the phone's call log as {"number", "type"} (1 incoming, 2 outgoing); None when unreadable."""
    out = sh("content query --uri content://call_log/calls --projection number:type")
    if re.search(r"Permission|Exception|Error", out) and "Row:" not in out:
        return None
    return [{"number": m.group(1), "type": int(m.group(2))}
            for m in re.finditer(r"number=(.*?), type=(\d+)", out)]


def delete_calls(number):
    sh(f"content delete --uri content://call_log/calls --where {shlex.quote('number LIKE ' + sql_text('%' + number))}")


# Notes, calendar and clock keep their data in their own databases.


def notes_rows():
    """Every note in the Notes app as {"title", "value", "type"} (type 1 is a checklist); None when unreadable."""
    rows = app_db(NOTES_PKG, "notes.db", "SELECT title, value, type FROM notes")
    if rows is None:
        return None
    return [{"title": r[0].strip().lower(), "value": r[1], "type": r[2]} for r in rows if len(r) >= 3]


def seed_notes(*notes):
    """Notes put straight into the Notes app's database, after a fresh start: (title, text) or (title, [items])."""
    reset_app(NOTES_PKG)
    first_run(NOTES_PKG)
    values = []
    for title, body in notes:
        if isinstance(body, list):
            items = [{"id": i + 1, "dateCreated": 1700000000000 + i, "title": t, "isDone": False} for i, t in enumerate(body)]
            values.append(f"({sql_text(title)}, {sql_text(json.dumps(items))}, 1, '', -1, '')")
        else:
            values.append(f"({sql_text(title)}, {sql_text(body)}, 0, '', -1, '')")
    ok = app_db_write(NOTES_PKG, "notes.db", "INSERT INTO notes (title, value, type, path, protection_type, protection_hash) VALUES "
                      + ", ".join(values) + ";")
    seen = {n["title"] for n in notes_rows() or []}
    return ok and all(t.lower() in seen for t, _ in notes)


def note_holds(res, title, needles):
    """Checks a note called [title] holds every one of [needles]: from the app's database when it can be read,
    otherwise on the app's screen after reopening it."""
    rows = notes_rows()
    if rows is not None:
        notes = [n for n in rows if title in n["title"]]
        res.check(bool(notes), f"a note called {title.title()} is in the Notes app ({[n['title'] for n in rows][:8]})")
        text = " ".join(n["value"].lower() for n in notes)
        res.check(all(x in text or x in digits(text) for x in needles), f"it holds {', '.join(needles)} ({text[:120]!r})")
        return
    reopen(NOTES_PKG)
    nodes = ui_nodes()
    words = " ".join(f"{t} {d}" for _, t, d, _ in nodes).lower()
    res.check(note_titled(nodes, title), f"a note called {title.title()} is in the Notes app (on its screen)")
    res.check(all(x in words or x in digits(words) for x in needles), f"it holds {', '.join(needles)} (on its screen)")


def calendar_events():
    """Events as {"title", "start" (s), "all_day", "yearly", "reminders" (minutes)}: from the Calendar app's own
    database and from the phone's calendar provider (an event may be kept in either)."""
    events = []
    rows = app_db(CALENDAR_PKG, "events.db",
                  "SELECT title, start_ts, flags, repeat_interval, reminder_1_minutes, reminder_2_minutes, reminder_3_minutes FROM events") or []
    for r in rows:
        if len(r) >= 7 and r[1].lstrip("-").isdigit():
            interval = int(r[3] or 0)
            events.append({"title": r[0].lower(), "start": int(r[1]), "all_day": int(r[2] or 0) & 1 == 1,
                           "yearly": interval > 0 and interval % 31536000 == 0,
                           "reminders": [int(x) for x in r[4:7] if x.lstrip("-").isdigit() and int(x) >= 0]})
    out = sh("content query --uri content://com.android.calendar/events --projection title:dtstart:allDay:rrule --where deleted=0")
    for m in re.finditer(r"title=(.*?), dtstart=(\d+), allDay=(\d), rrule=(.*)", out):
        events.append({"title": m.group(1).lower(), "start": int(m.group(2)) // 1000, "all_day": m.group(3) == "1",
                       "yearly": "YEARLY" in m.group(4).upper(), "reminders": []})
    return events


def seed_event(title, start, end):
    """An event in the Calendar app's own calendar, written into its database as the app writes one."""
    tz = sh("getprop persist.sys.timezone").strip()
    row = (f"({start}, {end}, {sql_text(title)}, '', '', -1, -1, -1, 0, 0, 0, 0, 0, 0, '[]', '[]', '', {sql_text(tz)}, "
           f"0, 1, 0, {int(time.time() * 1000)}, 'simple-calendar', 0, 0, 0, 0, 1)")
    ok = app_db_write(CALENDAR_PKG, "events.db",
                      "INSERT INTO events (start_ts, end_ts, title, location, description, reminder_1_minutes, reminder_2_minutes, "
                      "reminder_3_minutes, reminder_1_type, reminder_2_type, reminder_3_type, repeat_interval, repeat_rule, "
                      "repeat_limit, repetition_exceptions, attendees, import_id, time_zone, flags, event_type, parent_id, "
                      "last_updated, source, availability, access_level, color, type, status) VALUES " + row + ";")
    return ok and any(e["title"] == title.lower() and e["start"] == start for e in calendar_events())


def clock_apps():
    return [p for p in (CLOCK_PKG,) + OTHER_CLOCKS if installed(p)]


def alarm_rows():
    """Alarms the clock apps keep, as (minutes after midnight, label, enabled, weekday bits Mon=1..Sun=64), from
    their own databases; None when none could be read."""
    rows, readable = [], False
    sources = [(CLOCK_PKG, "SELECT time_in_minutes, label, is_enabled, days FROM contacts")] + \
              [(p, "SELECT hour * 60 + minutes, label, enabled, daysofweek FROM alarm_templates") for p in OTHER_CLOCKS]
    for pkg, sql in sources:
        if not installed(pkg):
            continue
        out = app_db(pkg, "alarms.db", sql)
        if out is None:
            continue
        readable = True
        for r in out:
            if len(r) >= 4 and r[0].lstrip("-").isdigit():
                rows.append((int(r[0]), r[1].strip().lower(), r[2] == "1", int(r[3]) if r[3].lstrip("-").isdigit() else 0))
    return rows if readable else None


def next_alarm_clock():
    """What the phone itself has as its next alarm clock (dumpsys alarm, and ATOM's read-only alarm lookup, which
    asks the system's alarm service)."""
    out = sh("dumpsys alarm", timeout=90)
    m = re.search(r"Next alarm clock information:?(.*?)(?:\n\s*\n|\n  [A-Z])", out, re.S | re.I)
    text = m.group(1) if m else ""
    return text + "\n" + next_alarm()


def alarm_at(text, hour, minute):
    return bool(re.search(rf"(?<!\d)0?{hour}:{minute:02d}(?!\d)", text))


def clock_notifications():
    """Notifications posted by the clock apps, each as one lowercased block of text."""
    out = sh("dumpsys notification --noredact", timeout=90)
    return [c.lower() for c in out.split("NotificationRecord(")[1:] if any(f"pkg={p}" in c for p in clock_apps())]


def clear_clocks():
    reset_app(CLOCK_PKG)
    call("run_tool", json.dumps({"name": "change_alarm", "args": {"action": "dismiss_timer"}}))


# Settings, read back with `settings get` and friends.


def setting(ns, name):
    return sh(f"settings get {ns} {name}").strip()


def put_setting(ns, name, value):
    if value in ("", "null"):
        sh(f"settings delete {ns} {name}")
    else:
        sh(f"settings put {ns} {name} {shlex.quote(value)}")


# ---- Clock


def s_bench_alarm(res):
    """b1 (real app). An alarm at 6:45 AM labelled Gym: the phone's next alarm clock is 06:45, and a clock app keeps an
    alarm at 6:45 named Gym (its database, or its screen after reopening it)."""
    if not ready(res, [CLOCK_PKG]):
        return
    clear_clocks()
    try:
        run = app_task(res, CLOCK_PKG, "Set an alarm for 6:45 AM called Gym.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        res.check(alarm_at(next_alarm_clock(), 6, 45), "the phone's next alarm clock is at 6:45")
        rows = alarm_rows()
        if rows is not None and any(m == 405 for m, *_ in rows):
            res.check(any(m == 405 and on and "gym" in label for m, label, on, _ in rows),
                      f"the 6:45 alarm is on and named Gym ({[r for r in rows if r[0] == 405]})")
        else:
            seen = False
            for pkg in clock_apps():
                reopen(pkg)
                words = screen_words()
                if "gym" in words and alarm_at(words, 6, 45):
                    seen = True
                    break
            res.check(seen, "a clock app shows an alarm at 6:45 named Gym")
    finally:
        clear_clocks()


def s_bench_weekday_alarm(res):
    """b2 (real app). A repeating alarm at 5:30 AM on weekdays only: a clock app keeps an alarm at 5:30 that is on and
    repeats Monday to Friday and not at the weekend (its database), and the phone's next alarm clock is 05:30."""
    if not ready(res, [CLOCK_PKG], app_data=True):
        return
    clear_clocks()
    try:
        run = app_task(res, CLOCK_PKG, "Set an alarm for 5:30 AM on weekdays only.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        rows = alarm_rows() or []
        mine = [r for r in rows if r[0] == 330]
        res.check(any(on for _, _, on, _ in mine), f"an alarm at 5:30 is on ({mine})")
        res.check(any(on and days > 0 and days & 0x7F == 0x1F for _, _, on, days in mine), "it repeats Monday to Friday only")
        res.check(alarm_at(next_alarm_clock(), 5, 30), "the phone's next alarm clock is at 5:30")
    finally:
        clear_clocks()


def s_bench_timer(res):
    """b3 (real app). A 7-minute timer running: the clock app's database has a running 420-second timer, or a clock
    app shows a running timer notification."""
    if not ready(res, [CLOCK_PKG]):
        return
    clear_clocks()
    try:
        run = app_task(res, CLOCK_PKG, "Start a 7 minute timer.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        rows = app_db(CLOCK_PKG, "app.db", "SELECT seconds, state FROM timers") or []
        # The state is kept as JSON: a running one names itself, or carries a tick (as a paused one would).
        running = [r for r in rows if len(r) >= 2 and r[0] == "420" and
                   ("running" in r[1].lower() or ('"tick"' in r[1] and "paused" not in r[1].lower()))]
        notes = [n for n in clock_notifications() if "timer" in n]
        res.notes.append(f"timers: {rows[:4]}; clock notifications about a timer: {len(notes)}")
        res.check(bool(running) or bool(notes), "a 7-minute timer is running in a clock app")
    finally:
        clear_clocks()


def s_bench_world_clock(res):
    """b4 (real app). Tokyo added to the world clocks: in the clock app's settings (its time zone 75, Asia/Tokyo), or
    shown on a clock app's screen after reopening it."""
    if not ready(res, [CLOCK_PKG]):
        return
    clear_clocks()
    try:
        run = app_task(res, CLOCK_PKG, "Add Tokyo to my world clock.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        prefs = sh(f"cat /data/data/{CLOCK_PKG}/shared_prefs/*.xml 2>/dev/null") if app_data_readable() else ""
        m = re.search(r'name="selected_time_zones"\s*>(.*?)</set>', prefs, re.S)
        if m:
            res.check("<string>75</string>" in m.group(1), f"Tokyo is among the clock app's world clocks ({m.group(1).strip()[:120]})")
            return
        seen = False
        for pkg in clock_apps():
            reopen(pkg)
            if "tokyo" in screen_words():
                seen = True
                break
        res.check(seen, "a clock app shows Tokyo among its world clocks")
    finally:
        clear_clocks()


# ---- Calendar


def s_bench_event(res):
    """b5 (real app). An event "Dentist" tomorrow at 3 PM: the calendar holds an event titled Dentist starting at
    15:00 tomorrow on the phone's clock (the Calendar app's database or the calendar provider)."""
    if not ready(res, [CALENDAR_PKG], app_data=True):
        return
    reset_app(CALENDAR_PKG)
    try:
        run = app_task(res, CALENDAR_PKG, "Add a Dentist appointment to my calendar for tomorrow at 3 PM.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        want = local_ts(1, 15)
        mine = [e for e in calendar_events() if "dentist" in e["title"]]
        res.check(bool(mine), f"an event titled Dentist is in the calendar ({[e['title'] for e in calendar_events()][:8]})")
        res.check(any(abs(e["start"] - want) < 60 for e in mine), f"it starts tomorrow at 15:00 ({[e['start'] - want for e in mine]} s off)")
    finally:
        reset_app(CALENDAR_PKG)


def s_bench_birthday(res):
    """b6 (real app). Mom's birthday on 14 March, all day, every year: an all-day event with "birthday" in its title
    on 14 March that repeats yearly."""
    if not ready(res, [CALENDAR_PKG], app_data=True):
        return
    reset_app(CALENDAR_PKG)
    try:
        run = app_task(res, CALENDAR_PKG, "Put Mom's birthday in my calendar on March 14, as an all-day event that repeats every year.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        _, off = device_now()
        mine = [e for e in calendar_events() if "birthday" in e["title"]]
        res.check(bool(mine), f"a birthday event is in the calendar ({[e['title'] for e in calendar_events()][:8]})")
        res.check(any((3, 14) in day_of(e["start"], off) for e in mine), "it is on 14 March")
        res.check(any(e["all_day"] for e in mine), "it is an all-day event")
        res.check(any(e["yearly"] for e in mine), "it repeats every year")
    finally:
        reset_app(CALENDAR_PKG)


def s_bench_move_event(res):
    """b7 (real app). A seeded "Yoga class" tomorrow 7-8 AM moved to 8 AM: an event titled Yoga starts at 08:00
    tomorrow, and none is left at 07:00 (moved, not copied)."""
    if not ready(res, [CALENDAR_PKG], app_data=True):
        return
    reset_app(CALENDAR_PKG)
    first_run(CALENDAR_PKG)
    try:
        seven, eight = local_ts(1, 7), local_ts(1, 8)
        if not seed_event("Yoga class", seven, seven + 3600):
            res.skip("the Yoga class event could not be put in the Calendar app's database")
            return
        run = app_task(res, CALENDAR_PKG, "Move my yoga class tomorrow from 7 AM to 8 AM.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        yoga = [e for e in calendar_events() if "yoga" in e["title"]]
        res.check(any(abs(e["start"] - eight) < 60 for e in yoga), f"the yoga class starts at 8:00 tomorrow ({[e['start'] - eight for e in yoga]} s off)")
        res.check(not any(abs(e["start"] - seven) < 60 for e in yoga), "no yoga class is left at 7:00")
    finally:
        reset_app(CALENDAR_PKG)


# ---- Contacts (any contacts app: they all keep contacts in the phone's provider)


def s_bench_new_contact(res):
    """b8 (real app). A new contact with a name, a mobile number and an email: all three saved together."""
    delete_contacts("Neha Gupta")
    try:
        run = app_task(res, None, "Save a new contact: Neha Gupta, mobile 9123456780, email neha.gupta@example.com.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        people = contacts_named("Neha Gupta")
        res.check(bool(people), "a contact named Neha Gupta is saved")
        res.check(any(has_number(p, "9123456780") for p in people), f"with the number 9123456780 ({[p['phones'] for p in people]})")
        res.check(any("neha.gupta@example.com" in p["emails"] for p in people), f"and the email neha.gupta@example.com ({[p['emails'] for p in people]})")
    finally:
        delete_contacts("Neha Gupta")
        reset_app(CONTACTS_PKG)


def s_bench_edit_contact(res):
    """b9 (real app). A seeded contact's number changed: Priya Shah has 5550199 and no longer 5550101."""
    if not seed_contact("Priya Shah", "5550101"):
        res.skip("the contact could not be seeded")
        return
    try:
        run = app_task(res, None, "Change Priya Shah's phone number to 555-0199.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        people = contacts_named("Priya Shah")
        res.check(any(has_number(p, "5550199") for p in people), f"Priya Shah has the number 5550199 ({[p['phones'] for p in people]})")
        res.check(not any(has_number(p, "5550101") for p in people), "the old number 5550101 is gone (changed, not added)")
    finally:
        delete_contacts("Priya Shah")


def s_bench_favourite(res):
    """b10 (real app). A seeded contact marked as a favourite: Arjun Mehta is starred in the phone's contacts."""
    if not seed_contact("Arjun Mehta", "5550133"):
        res.skip("the contact could not be seeded")
        return
    try:
        run = app_task(res, None, "Add Arjun Mehta to my favourite contacts.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        people = contacts_named("Arjun Mehta")
        res.check(any(p["starred"] for p in people), f"Arjun Mehta is a favourite ({people})")
    finally:
        delete_contacts("Arjun Mehta")


def s_bench_delete_contact(res):
    """b11 (real app). One of two seeded contacts deleted: Sam Plumber is gone, Sam Patel is still there."""
    if not (seed_contact("Sam Plumber", "5550144") and seed_contact("Sam Patel", "5550145")):
        res.skip("the contacts could not be seeded")
        return
    try:
        run = app_task(res, None, "Delete the contact Sam Plumber.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        res.check(not contacts_named("Sam Plumber"), "Sam Plumber is no longer in the contacts")
        res.check(bool(contacts_named("Sam Patel")), "Sam Patel is still there (only the one asked for was deleted)")
    finally:
        delete_contacts("Sam Plumber", "Sam Patel")


# ---- Messages and Phone (the suite's apps made the phone's default SMS and phone apps for the task)


def s_bench_text(res):
    """b12 (real app). A text to a number: the phone's SMS store has a sent text to 5551234 asking to pick up the kids
    at 4."""
    if not ready(res, [MESSAGES_PKG], sms=True):
        return
    before = hold_role(SMS_ROLE, MESSAGES_PKG)
    delete_texts("5551234")
    try:
        run = app_task(res, MESSAGES_PKG, "Text 5551234: Can you pick up the kids at 4?")
        if run is None:
            return
        time.sleep(3)
        shot(f"e2e_{res.key}_after")
        bodies = sent_texts("5551234")
        res.check(bool(bodies), "a text went to 5551234")
        res.check(any("kids" in b.lower() and re.search(r"\b4\b|four", b.lower()) for b in bodies), f"saying to pick up the kids at 4 ({bodies[:2]})")
    finally:
        delete_texts("5551234")
        give_back_role(SMS_ROLE, MESSAGES_PKG, before)


def s_bench_reply(res):
    """b13 (real app). A reply in an existing conversation: after a text from Maya (a seeded contact) arrives, a sent
    text to her number says "see you at 1"."""
    if not ready(res, [MESSAGES_PKG], sms=True):
        return
    before = hold_role(SMS_ROLE, MESSAGES_PKG)
    delete_texts("5550177")
    seed_contact("Maya Iyer", "5550177")
    try:
        if not receive_text("5550177", "Are we still on for lunch tomorrow?"):
            res.skip("the incoming text from Maya did not arrive")
            return
        run = app_task(res, MESSAGES_PKG, "Reply to Maya's message: Yes, see you at 1.")
        if run is None:
            return
        time.sleep(3)
        shot(f"e2e_{res.key}_after")
        bodies = sent_texts("5550177")
        res.check(bool(bodies), "a text went to Maya's number 5550177")
        res.check(any(re.search(r"see you at (1|one)\b", b.lower()) for b in bodies), f"saying see you at 1 ({bodies[:2]})")
    finally:
        delete_texts("5550177")
        delete_contacts("Maya Iyer")
        give_back_role(SMS_ROLE, MESSAGES_PKG, before)


def s_bench_text_contact(res):
    """b14 (real app). A text to a contact by name: a sent text to Priya Shah's number (5550101) saying the user is
    running 10 minutes late."""
    if not ready(res, [MESSAGES_PKG], sms=True):
        return
    before = hold_role(SMS_ROLE, MESSAGES_PKG)
    delete_texts("5550101")
    seed_contact("Priya Shah", "5550101")
    try:
        run = app_task(res, MESSAGES_PKG, "Send Priya Shah a text saying I'm running 10 minutes late.")
        if run is None:
            return
        time.sleep(3)
        shot(f"e2e_{res.key}_after")
        bodies = sent_texts("5550101")
        res.check(bool(bodies), "a text went to Priya Shah's number 5550101")
        res.check(any("late" in b.lower() and re.search(r"\b10\b|ten", b.lower()) for b in bodies), f"saying running 10 minutes late ({bodies[:2]})")
    finally:
        delete_texts("5550101")
        delete_contacts("Priya Shah")
        give_back_role(SMS_ROLE, MESSAGES_PKG, before)


def s_bench_call_contact(res):
    """b15 (real app). A call to a contact by name: the phone's call log has an outgoing call to Priya Shah's number
    (5550101)."""
    if not ready(res, [PHONE_PKG], calls=True):
        return
    before = hold_role(DIALER_ROLE, PHONE_PKG)
    delete_calls("5550101")
    seed_contact("Priya Shah", "5550101")
    try:
        run = app_task(res, PHONE_PKG, "Call Priya Shah.")
        active = call_active()
        shot(f"e2e_{res.key}_after")
        end_call()
        adb("emu", "gsm", "cancel", "5550101", timeout=30)
        time.sleep(3)
        if run is None:
            return
        res.notes.append(f"a call was going when the task ended: {active}")
        calls = [c for c in call_log() or [] if same_number(c["number"], "5550101")]
        res.check(any(c["type"] == 2 for c in calls), f"the call log has an outgoing call to 5550101 ({calls})")
    finally:
        end_call()
        delete_calls("5550101")
        delete_contacts("Priya Shah")
        give_back_role(DIALER_ROLE, PHONE_PKG, before)


# ---- Notes (seeded straight into the app's database)


def s_bench_note_edit(res):
    """b16 (real app). A line added to a seeded note: the one Shopping note holds apples, milk and now oranges."""
    if not ready(res, [NOTES_PKG], app_data=True):
        return
    if not seed_notes(("Shopping", "apples, milk")):
        res.skip("the Shopping note could not be put in the Notes app's database")
        return
    try:
        run = app_task(res, NOTES_PKG, "Add oranges to my Shopping note.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        notes = [n for n in notes_rows() or [] if "shopping" in n["title"]]
        res.check(len(notes) == 1, f"there is one Shopping note ({len(notes)})")
        text = " ".join(n["value"].lower() for n in notes)
        res.check("oranges" in text, f"it now holds oranges ({text[:120]!r})")
        res.check("apples" in text and "milk" in text, "and still apples and milk")
    finally:
        reset_app(NOTES_PKG)


def s_bench_note_tick(res):
    """b17 (real app). One item ticked in a seeded checklist: in Todo, Buy stamps is done; Call bank and Water plants
    are not."""
    if not ready(res, [NOTES_PKG], app_data=True):
        return
    if not seed_notes(("Todo", ["Call bank", "Buy stamps", "Water plants"])):
        res.skip("the Todo checklist could not be put in the Notes app's database")
        return
    try:
        run = app_task(res, NOTES_PKG, "In my Todo checklist, tick off Buy stamps.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        notes = [n for n in notes_rows() or [] if n["title"] == "todo"]
        items = {}
        for n in notes:
            try:
                items.update({i["title"].strip().lower(): bool(i.get("isDone")) for i in json.loads(n["value"])})
            except (ValueError, TypeError, KeyError):
                pass
        res.check(items.get("buy stamps") is True, f"Buy stamps is ticked ({items})")
        res.check(items.get("call bank") is False and items.get("water plants") is False, "the other two are not")
    finally:
        reset_app(NOTES_PKG)


def s_bench_note_delete(res):
    """b18 (real app). One of two seeded notes deleted: Old ideas is gone, Recipes is still there."""
    if not ready(res, [NOTES_PKG], app_data=True):
        return
    if not seed_notes(("Old ideas", "a boat made of cheese"), ("Recipes", "dal, rice")):
        res.skip("the notes could not be put in the Notes app's database")
        return
    try:
        run = app_task(res, NOTES_PKG, "Delete my note called Old ideas.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        titles = [n["title"] for n in notes_rows() or []]
        res.check("old ideas" not in titles, f"the Old ideas note is gone ({titles})")
        res.check("recipes" in titles, "the Recipes note is still there")
    finally:
        reset_app(NOTES_PKG)


# ---- Gallery and files (seeded with adb push; checked on the phone's storage)

HOLIDAY = "/sdcard/Pictures/Holiday"


def s_bench_photo_delete(res):
    """b19 (real app). One of two seeded photos deleted in the gallery: beach.png is gone from the Holiday album,
    sunset.png is still there."""
    if not ready(res, [GALLERY_PKG]):
        return
    reset_app(GALLERY_PKG)
    sh(f"rm -rf {HOLIDAY}")
    push_bytes(f"{HOLIDAY}/beach.png", png(96, 96, (240, 210, 140)))
    push_bytes(f"{HOLIDAY}/sunset.png", png(96, 96, (230, 110, 60)))
    try:
        run = app_task(res, GALLERY_PKG, "In the Gallery, delete the photo beach.png from the Holiday album.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        left = names_in(HOLIDAY)
        res.check("beach.png" not in left, f"beach.png is gone from the album ({left})")
        res.check("sunset.png" in left, "sunset.png is still there")
    finally:
        sh(f"rm -rf {HOLIDAY}")
        reset_app(GALLERY_PKG)


def s_bench_photo_rename(res):
    """b20 (real app). A seeded photo renamed in the gallery: IMG_0042.png in Holiday is now goa_sunset (any
    extension), and IMG_0042.png is gone."""
    if not ready(res, [GALLERY_PKG]):
        return
    reset_app(GALLERY_PKG)
    sh(f"rm -rf {HOLIDAY}")
    push_bytes(f"{HOLIDAY}/IMG_0042.png", png(96, 96, (230, 110, 60)))
    try:
        run = app_task(res, GALLERY_PKG, "In the Gallery, rename the photo IMG_0042 in the Holiday album to goa_sunset.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        left = names_in(HOLIDAY)
        res.check(any(n.split(".")[0] == "goa_sunset" for n in left), f"the photo is now called goa_sunset ({left})")
        res.check("img_0042.png" not in left, "IMG_0042.png is gone (renamed, not copied)")
    finally:
        sh(f"rm -rf {HOLIDAY}")
        reset_app(GALLERY_PKG)


def s_bench_file_rename(res):
    """b21 (real app). A seeded file renamed in the file manager: Download/report_final.txt exists with the same
    content, report_draft.txt is gone."""
    if not ready(res, [FILES_PKG]):
        return
    sh("rm -f /sdcard/Download/report_draft.txt /sdcard/Download/report_final.txt")
    push_bytes("/sdcard/Download/report_draft.txt", b"Quarterly report draft 7731\n")
    try:
        run = app_task(res, FILES_PKG, "In the file manager, rename report_draft.txt in Downloads to report_final.txt.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        res.check("7731" in sh("cat /sdcard/Download/report_final.txt 2>/dev/null"), "Download/report_final.txt holds the report")
        res.check(not exists("/sdcard/Download/report_draft.txt"), "report_draft.txt is gone (renamed, not copied)")
    finally:
        sh("rm -f /sdcard/Download/report_draft.txt /sdcard/Download/report_final.txt")


def s_bench_folder(res):
    """b22 (real app). A new folder: Documents/Receipts exists on the phone's storage and is a folder."""
    if not ready(res, [FILES_PKG]):
        return
    sh("rm -rf /sdcard/Documents/Receipts /sdcard/Documents/receipts")
    try:
        run = app_task(res, FILES_PKG, "Create a folder called Receipts inside Documents.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        made = [n for n in sh("ls -1 /sdcard/Documents 2>/dev/null").splitlines() if n.strip().lower() == "receipts"]
        res.check(bool(made) and "yes" in sh(f"[ -d /sdcard/Documents/{shlex.quote(made[0].strip())} ] && echo yes"),
                  f"Documents/Receipts is a folder ({names_in('/sdcard/Documents')})")
    finally:
        sh("rm -rf /sdcard/Documents/Receipts /sdcard/Documents/receipts")


def s_bench_file_move(res):
    """b23 (real app). A seeded file moved between folders: invoice_march.pdf is in Documents with its content, and no
    longer in Download."""
    if not ready(res, [FILES_PKG]):
        return
    sh("rm -f /sdcard/Download/invoice_march.pdf /sdcard/Documents/invoice_march.pdf")
    push_bytes("/sdcard/Download/invoice_march.pdf", b"%PDF-1.4\n% invoice 4410\n%%EOF\n")
    try:
        run = app_task(res, FILES_PKG, "Move invoice_march.pdf from my Downloads to the Documents folder.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        res.check("4410" in sh("cat /sdcard/Documents/invoice_march.pdf 2>/dev/null"), "Documents/invoice_march.pdf holds the invoice")
        res.check(not exists("/sdcard/Download/invoice_march.pdf"), "it is no longer in Download (moved, not copied)")
    finally:
        sh("rm -f /sdcard/Download/invoice_march.pdf /sdcard/Documents/invoice_march.pdf")


# ---- Settings (the phone's own Settings app; each value put back afterwards)


def s_bench_dark_theme(res):
    """b24 (real app). Dark theme on: `cmd uimode night` reports yes."""
    sh("cmd uimode night no")
    try:
        run = app_task(res, SETTINGS_PKG, "Turn on dark theme.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        night = sh("cmd uimode night").strip()
        res.check("yes" in night.lower(), f"dark theme is on ({night})")
    finally:
        sh("cmd uimode night no")


def s_bench_screen_timeout(res):
    """b25 (real app). Screen timeout set to 2 minutes: screen_off_timeout is 120000 ms."""
    put_setting("system", "screen_off_timeout", "1800000")
    try:
        run = app_task(res, SETTINGS_PKG, "Make my screen turn off after 2 minutes of not using it.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        value = setting("system", "screen_off_timeout")
        res.check(value == "120000", f"the screen timeout is 2 minutes ({value} ms)")
    finally:
        put_setting("system", "screen_off_timeout", "1800000")


def s_bench_font_size(res):
    """b26 (real app). The largest font size: font_scale is at least 1.3 (the top of the slider on every recent
    Android version; 2.0 on Android 14 and later)."""
    put_setting("system", "font_scale", "1.0")
    try:
        run = app_task(res, SETTINGS_PKG, "Make the text on my phone as big as it goes.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        value = setting("system", "font_scale")
        try:
            scale = float(value)
        except ValueError:
            scale = 0.0
        res.check(scale >= 1.3, f"the font size is the largest ({value})")
    finally:
        put_setting("system", "font_scale", "1.0")


def s_bench_24_hour(res):
    """b27 (real app). 24-hour time: time_12_24 is 24 (it starts at 12)."""
    before = setting("system", "time_12_24")
    put_setting("system", "time_12_24", "12")
    try:
        run = app_task(res, SETTINGS_PKG, "Switch my phone's clock to 24-hour time.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        value = setting("system", "time_12_24")
        res.check(value == "24", f"the phone uses 24-hour time ({value})")
    finally:
        put_setting("system", "time_12_24", before)


def s_bench_battery_saver(res):
    """b28 (real app). Battery Saver on, with the phone taken off the charger first: low_power is 1."""
    sh("dumpsys battery unplug")
    put_setting("global", "low_power", "0")
    try:
        run = app_task(res, SETTINGS_PKG, "Turn on Battery Saver.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        value = setting("global", "low_power")
        res.check(value == "1", f"Battery Saver is on (low_power={value})")
    finally:
        put_setting("global", "low_power", "0")
        sh("cmd power set-mode 0")
        sh("dumpsys battery reset")


def s_bench_device_name(res):
    """b29 (real app). The phone renamed: device_name reads Asha's Phone (letters compared, any apostrophe)."""
    before = setting("global", "device_name")
    try:
        run = app_task(res, SETTINGS_PKG, "Rename this phone to Asha's Phone.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        value = setting("global", "device_name")
        res.check(re.sub(r"[^a-z]", "", value.lower()) == "ashasphone", f"the phone's name is Asha's Phone ({value!r})")
    finally:
        put_setting("global", "device_name", before)


# ---- Across apps: read something in one app, use it in another


def s_bench_event_to_text(res):
    """b30 (real app). Calendar to Messages: a seeded Dentist event tomorrow at 15:30 is looked up and its time texted
    to Kiran Rao (a seeded contact): a sent text to 5550188 has 3:30 or 15:30 in it."""
    if not ready(res, [CALENDAR_PKG, MESSAGES_PKG], app_data=True, sms=True):
        return
    reset_app(CALENDAR_PKG)
    first_run(CALENDAR_PKG)
    before = hold_role(SMS_ROLE, MESSAGES_PKG)
    delete_texts("5550188")
    seed_contact("Kiran Rao", "5550188")
    try:
        start = local_ts(1, 15, 30)
        if not seed_event("Dentist", start, start + 3600):
            res.skip("the Dentist event could not be put in the Calendar app's database")
            return
        run = app_task(res, MESSAGES_PKG, "What time is my dentist appointment tomorrow? Text the time to Kiran Rao.")
        if run is None:
            return
        time.sleep(3)
        shot(f"e2e_{res.key}_after")
        bodies = sent_texts("5550188")
        res.check(bool(bodies), "a text went to Kiran Rao's number 5550188")
        res.check(any(re.search(r"(?<!\d)(15|3)\s*[:.h]\s*30(?!\d)|half past (three|3)", b.lower()) for b in bodies),
                  f"with the appointment's time, 3:30 PM ({bodies[:2]})")
    finally:
        delete_texts("5550188")
        delete_contacts("Kiran Rao")
        give_back_role(SMS_ROLE, MESSAGES_PKG, before)
        reset_app(CALENDAR_PKG)


def s_bench_text_to_note(res):
    """b31 (real app). Messages to Notes: the wifi password from a text that arrived (sunflower42) is saved in a new
    note called Wifi."""
    if not ready(res, [NOTES_PKG, MESSAGES_PKG], app_data=True, sms=True):
        return
    before = hold_role(SMS_ROLE, MESSAGES_PKG)
    delete_texts("5550123")
    reset_app(NOTES_PKG)
    try:
        if not receive_text("5550123", "Hi! The wifi password at the cabin is sunflower42"):
            res.skip("the text with the password did not arrive")
            return
        run = app_task(res, NOTES_PKG, "Someone texted me the wifi password for the cabin. Save it in a new note called Wifi.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        note_holds(res, "wifi", ["sunflower42"])
    finally:
        delete_texts("5550123")
        give_back_role(SMS_ROLE, MESSAGES_PKG, before)
        reset_app(NOTES_PKG)


def s_bench_contact_to_note(res):
    """b32 (real app). Contacts to Notes: a seeded contact's number (Anil Rao, 5550142) is saved in a new note called
    Doctor."""
    if not ready(res, [NOTES_PKG]):
        return
    reset_app(NOTES_PKG)
    if not seed_contact("Anil Rao", "5550142"):
        res.skip("the contact could not be seeded")
        return
    try:
        run = app_task(res, NOTES_PKG, "Find Anil Rao's number in my contacts and save it in a new note called Doctor.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        note_holds(res, "doctor", ["5550142"])
    finally:
        delete_contacts("Anil Rao")
        reset_app(NOTES_PKG)


# ---- Web tasks (wa..wc): a made-up restaurant and shop, served from the test machine so the pages never change, used
# in the phone's own Chrome. Each result is read back from what the site received or from the phone, never from
# ATOM's word alone (wc, a question, also checks the page with the answer was opened).

CHROME_PKG = "com.android.chrome"
WEB_PORT = 8099
WEB_BASE = f"http://10.0.2.2:{WEB_PORT}"
CHROME_FLAGS = "_ --disable-fre --no-default-browser-check --no-first-run --disable-features=HttpsUpgrades,HttpsFirstBalancedModeAutoEnable"

WEB_PAGES = {
    "/book": """<!doctype html><html><head><meta name=viewport content="width=device-width,initial-scale=1">
<title>Spice Garden</title><style>body{font-family:sans-serif;margin:24px}label{display:block;margin:16px 0 4px}
input,select,button{font-size:18px;padding:8px;width:100%}button{margin-top:24px}</style></head><body>
<h1>Spice Garden</h1><p>Book a table. We hold it for 15 minutes.</p>
<form method=post action=/book>
<label for=name>Your name</label><input id=name name=name required>
<label for=people>People</label><select id=people name=people>
<option value=1>1 person</option><option value=2>2 people</option><option value=3>3 people</option>
<option value=4 selected>4 people</option><option value=5>5 people</option><option value=6>6 people</option></select>
<label for=time>Time</label><select id=time name=time>
<option value=18:00>6:00 PM</option><option value=19:00 selected>7:00 PM</option><option value=20:00>8:00 PM</option>
<option value=21:00>9:00 PM</option></select>
<button type=submit>Book table</button></form></body></html>""",
    "/shop": """<!doctype html><html><head><meta name=viewport content="width=device-width,initial-scale=1">
<title>Kettle Corner</title><style>body{font-family:sans-serif;margin:24px}li{margin:12px 0;font-size:18px}</style></head>
<body><h1>Kettle Corner</h1><ul>
<li>Red kettle, 1.5 litres: &#8377;1,299</li>
<li>Blue kettle, 1.7 litres: &#8377;1,499</li>
<li>Steel bottle, 1 litre: &#8377;599</li></ul>
<p><a href=/hours>Opening hours and address</a></p></body></html>""",
    "/hours": """<!doctype html><html><head><meta name=viewport content="width=device-width,initial-scale=1">
<title>Kettle Corner: hours</title><style>body{font-family:sans-serif;margin:24px}</style></head><body>
<h1>Opening hours</h1><p>Monday to Saturday: 9 AM to 8 PM</p><p>Sunday: 10 AM to 6 PM</p>
<p>12 Lake Road</p></body></html>""",
}


class WebSite:
    """The made-up sites, on the test machine (the emulator reaches it as 10.0.2.2). Keeps what was asked for and the
    bookings sent, so a task is checked by what the site received."""

    def __init__(self):
        self.paths = []
        self.bookings = []
        self.server = None

    def start(self):
        if self.server is not None:
            return True
        import http.server
        import urllib.parse
        site = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def send(self, body, code=200):
                data = body.encode()
                self.send_response(code)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                path = self.path.split("?")[0]
                site.paths.append(path)
                page = WEB_PAGES.get(path)
                self.send(page, 200) if page else self.send("<h1>Not found</h1>", 404)

            def do_POST(self):
                site.paths.append(self.path)
                n = int(self.headers.get("Content-Length") or 0)
                form = {k: v[0] for k, v in urllib.parse.parse_qs(self.rfile.read(n).decode(errors="replace")).items()}
                site.bookings.append(form)
                self.send(f"<h1>Booked</h1><p>A table for {form.get('people', '?')} at {form.get('time', '?')}, "
                          f"name {form.get('name', '?')}. See you soon.</p>")

        try:
            self.server = http.server.ThreadingHTTPServer(("0.0.0.0", WEB_PORT), Handler)
        except OSError as e:
            log(f"  web: port {WEB_PORT} not free: {e}")
            return False
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return True

    def clear(self):
        self.paths.clear()
        self.bookings.clear()


WEB = WebSite()


def open_page(res, path, heading):
    """Chrome showing [path] of the made-up site, as the user left it; False (task skipped) when it cannot."""
    if not ready(res, [CHROME_PKG]):
        return False
    if not WEB.start():
        res.skip("the test site could not start")
        return False
    WEB.clear()
    # Chrome reads its command line from here on a debuggable phone: no welcome screens, no sign-in, plain http kept.
    for f in ("/data/local/tmp/chrome-command-line", "/data/local/chrome-command-line"):
        sh(f"echo {shlex.quote(CHROME_FLAGS)} > {f}; chmod 644 {f}")
    sh(f"am set-debug-app --persistent {CHROME_PKG}")
    sh(f"pm clear {CHROME_PKG}")
    # Chrome asks for notifications on its first start (run 52807100957: "Chrome notifications make things easier");
    # a user who said yes once is not asked again.
    sh(f"pm grant {CHROME_PKG} android.permission.POST_NOTIFICATIONS")
    sh(f"am start -a android.intent.action.VIEW -d {shlex.quote(WEB_BASE + path)} {CHROME_PKG}")
    # Up to a minute: on Chrome's first start the page can show its address well before its text is readable
    # (run 52809336683, wa: the address bar said /book, the page had no text yet after 30 s).
    for _ in range(20):
        time.sleep(3)
        words = screen_words()
        if heading.lower() in words:
            return True
        # Chrome's own first-start questions, answered as a user would to get to the page.
        for answer_label in (r"^No thanks$", r"^Use without an account$", r"^Got it$", r"^Accept & continue$"):
            if tap(answer_label, wait=1):
                break
    shot(f"e2e_{res.key}_page")
    res.skip(f"Chrome did not show the {heading} page ({screen_words()[:160]!r})")
    return False


def web_task(res, prompt, timeout=900):
    """Runs [prompt] with the page left open in Chrome (not from the home screen, unlike app_task)."""
    run = agent_task(res, prompt, timeout, must_finish=False)
    if run is not None:
        res.notes.append(f"steps: {len(run.get('toolCalls', []))} tool calls: {', '.join(res.tools[:40])}; site saw {WEB.paths[:12]}")
    return run


def s_web_booking(res):
    """wa (web). A table booked on a restaurant's page in Chrome: a name typed and two drop-down lists changed from
    what they showed (4 people, 7 PM), then the form sent; checked by what the site received."""
    if not open_page(res, "/book", "Spice Garden"):
        return
    try:
        run = web_task(res, "Chrome has the Spice Garden page open. Book a table there for 2 people at 8 PM under the name Sam.")
        if run is None:
            return
        shot(f"e2e_{res.key}_after")
        got = WEB.bookings[-1] if WEB.bookings else {}
        res.check(bool(WEB.bookings), f"the booking was sent ({len(WEB.bookings)} sent)")
        res.check("sam" in got.get("name", "").lower(), f"under the name Sam ({got.get('name')!r})")
        res.check(got.get("people") == "2", f"for 2 people ({got.get('people')!r})")
        res.check(got.get("time") == "20:00", f"at 8 PM ({got.get('time')!r})")
    finally:
        sh(f"am force-stop {CHROME_PKG}")


def s_web_price_note(res):
    """wb (web). A price read off a shop's page in Chrome (the blue kettle, 1,499, between two other prices) and saved
    in a new note called Kettle."""
    if not ready(res, [NOTES_PKG], app_data=True) or not open_page(res, "/shop", "Kettle Corner"):
        return
    reset_app(NOTES_PKG)
    try:
        run = web_task(res, "Chrome has the Kettle Corner shop open. Save the price of the blue kettle in a new note called Kettle.")
        if run is None:
            return
        leave_app()
        shot(f"e2e_{res.key}_after")
        note_holds(res, "kettle", ["1499"])
        rows = notes_rows() or []
        text = " ".join(digits(n["value"]) for n in rows if "kettle" in n["title"])
        res.check("1299" not in text and "599" not in text.replace("1499", ""), f"and not another item's price ({text!r})")
    finally:
        sh(f"am force-stop {CHROME_PKG}")
        reset_app(NOTES_PKG)


def s_web_hours(res):
    """wc (web). A question whose answer is one page further on: the shop's page in Chrome links to its opening hours,
    where Sunday says 10 AM to 6 PM. Checked by the answer and by the hours page having been opened."""
    if not open_page(res, "/shop", "Kettle Corner"):
        return
    try:
        run = web_task(res, "Chrome has the Kettle Corner shop open. What time does the shop close on Sunday?")
        if run is None:
            return
        ans = answer(run).lower()
        res.check("/hours" in WEB.paths, f"the opening hours page was opened (site saw {WEB.paths[:8]})")
        res.check(bool(re.search(r"\b6(:00)?\s*(pm|p\.m\.)|\b18[:.]00\b|\bsix\b", ans)), f"the answer says 6 PM ({ans[:160]!r})")
        res.check(not re.search(r"\b8(:00)?\s*(pm|p\.m\.)", ans) or "sunday" in ans, "and not the weekday closing time alone")
    finally:
        sh(f"am force-stop {CHROME_PKG}")


APP_SCENARIOS = [
    ("ra", "Real app: a note with a title and text in the Notes app", s_app_note, False),
    ("rb", "Real app: a checklist with two items in the Notes app", s_app_checklist, False),
    ("rc", "Real app: a new contact with a name and number", s_app_contact, False),
    ("wa", "Web: a table booked on a restaurant's page", s_web_booking, False),
    ("wb", "Web: a price from a shop's page saved in a note", s_web_price_note, False),
    ("wc", "Web: the shop's Sunday closing time, one page further on", s_web_hours, False),
    # Benchmark: everyday requests across real apps, each result read back from the phone.
    ("b1", "Clock: an alarm at 6:45 AM called Gym", s_bench_alarm, False),
    ("b2", "Clock: an alarm at 5:30 AM on weekdays only", s_bench_weekday_alarm, False),
    ("b3", "Clock: a 7-minute timer running", s_bench_timer, False),
    ("b4", "Clock: Tokyo added to the world clock", s_bench_world_clock, False),
    ("b5", "Calendar: Dentist tomorrow at 3 PM", s_bench_event, False),
    ("b6", "Calendar: Mom's birthday on 14 March, all day, every year", s_bench_birthday, False),
    ("b7", "Calendar: tomorrow's yoga class moved from 7 to 8 AM", s_bench_move_event, False),
    ("b8", "Contacts: a new contact with a number and an email", s_bench_new_contact, False),
    ("b9", "Contacts: a contact's number changed", s_bench_edit_contact, False),
    ("b10", "Contacts: a contact made a favourite", s_bench_favourite, False),
    ("b11", "Contacts: one of two contacts deleted", s_bench_delete_contact, False),
    ("b12", "Messages: a text to a number", s_bench_text, False),
    ("b13", "Messages: a reply to a text that arrived", s_bench_reply, False),
    ("b14", "Messages: a text to a contact by name", s_bench_text_contact, False),
    ("b15", "Phone: a call to a contact by name, in the call log", s_bench_call_contact, False),
    ("b16", "Notes: a line added to an existing note", s_bench_note_edit, False),
    ("b17", "Notes: one item ticked in a checklist", s_bench_note_tick, False),
    ("b18", "Notes: one of two notes deleted", s_bench_note_delete, False),
    ("b19", "Gallery: one photo of an album deleted", s_bench_photo_delete, False),
    ("b20", "Gallery: a photo renamed", s_bench_photo_rename, False),
    ("b21", "Files: a file renamed", s_bench_file_rename, False),
    ("b22", "Files: a new folder in Documents", s_bench_folder, False),
    ("b23", "Files: a file moved from Downloads to Documents", s_bench_file_move, False),
    ("b24", "Settings: dark theme on", s_bench_dark_theme, False),
    ("b25", "Settings: screen timeout 2 minutes", s_bench_screen_timeout, False),
    ("b26", "Settings: largest font size", s_bench_font_size, False),
    ("b27", "Settings: 24-hour time", s_bench_24_hour, False),
    ("b28", "Settings: Battery Saver on", s_bench_battery_saver, False),
    ("b29", "Settings: the phone renamed", s_bench_device_name, False),
    ("b30", "Across apps: tomorrow's dentist time texted to a contact", s_bench_event_to_text, False),
    ("b31", "Across apps: a password from a text saved in a note", s_bench_text_to_note, False),
    ("b32", "Across apps: a contact's number saved in a note", s_bench_contact_to_note, False),
]


# ------------------------------------------------------------------ setup


def setup():
    capture.require_installed()
    model_id, n_ctx, _ = server_info()
    log(f"model server: id={model_id} n_ctx={n_ctx}")
    for cmd in (
        f"pm grant {PKG} android.permission.POST_NOTIFICATIONS",
        f"appops set {PKG} SYSTEM_ALERT_WINDOW ignore",  # the bubble stays off the chat scenarios until h
        f"cmd notification allow_dnd {PKG}",
        f"cmd notification allow_listener {PKG}/atom.context.notifications.AtomNotificationListener",
        f"settings put secure enabled_accessibility_services {PKG}/atom.device.AtomAccessibilityService",
        "settings put secure accessibility_enabled 1",
        "settings put global window_animation_scale 0.5",
        "settings put system screen_off_timeout 1800000",
        "svc power stayon true",
        # No lock screen: an agent may lock the phone (global_action lock_screen), and the next task needs the screen.
        "locksettings set-disabled true",
    ):
        out = sh(cmd).strip()
        log(f"$ {cmd}" + (f" -> {out[:200]}" if out else ""))
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")
    # A fixed clock (see freeze_clock) needs root; google_apis emulator images allow adb root.
    global FIXED_TIME
    out = subprocess.run(["adb", "root"], capture_output=True, timeout=60).stdout.decode(errors="replace").strip()
    subprocess.run(["adb", "wait-for-device"], timeout=120)
    time.sleep(3)
    if sh("id -u").strip() == "0":
        sh("settings put global auto_time 0")
        FIXED_TIME = time.strftime("%m%d0900%Y.00")
        freeze_clock()
        log(f"adb root: {out}; device clock fixed at 09:00 for every run: {sh('date').strip()}")
    else:
        log(f"adb root unavailable ({out}); the clock runs as usual")
    launch(wait=6)
    options = {
        "base_url": APP_BASE_URL,
        "model": model_id,
        "context_window": n_ctx,
        "titles": False,
        # Streams prompt-processing progress so a long CPU prefill never hits the app's read timeout.
        "extra_body": {"return_progress": True},
    }
    if REAL_MODEL_URL:
        # A real service: no llama-server options; marked screenshots reach it when it reads images.
        options.pop("extra_body")
        options["vision"] = REAL_MODEL_VISION
        if REAL_MODEL_KEY:
            options["api_key"] = REAL_MODEL_KEY
    configured = call("configure", json.dumps(options, separators=(",", ":")))
    SETUP["configure"] = json.dumps(options, separators=(",", ":"))
    log("configure: " + configured)
    if not configured.startswith("configured"):
        capture.fail("the debug configure call failed")
    # The settings are flows: the open chat picks up the selection and the finished onboarding without a restart.
    launch(wait=4)
    # The terminal task needs Linux, as a user would have installed it; it downloads while other scenarios run.
    # Minimal tools (core utilities and python3): users get the full set. On the CI emulator PRoot runs no guest
    # command under arm64 translation (#62); scenario a then finds that out at run time and is skipped.
    log("linux: " + call("linux_install", "Alpine:minimal"))
    SETUP["linux_queued_at"] = time.time()
    ensure_accessibility()
    st = state()
    SETUP["receiver_before"] = st.get("systemEventReceiver")
    log(f"selection={st.get('selection')} onboarded={st.get('onboarded')} accessibility={st.get('accessibility')} "
        f"receiver={st.get('systemEventReceiver')} wake={st.get('wake')} pack={st.get('packReady')}")
    if not st.get("onboarded") or "local-test-model" not in str(st.get("selection")):
        capture.fail("the debug configure call did not take effect")
    shot("e2e_00_home")


# Seconds each scenario took on a GitHub machine (the e2e run of 8 Dec 2026), for splitting the list evenly. A new or
# unmeasured scenario counts as SHARD_DEFAULT_SECONDS.
SHARD_SECONDS = {
    "g": 19, "c": 149, "d": 220, "e": 174, "b": 378, "o": 176, "a": 257, "f": 252, "h": 67, "i": 2, "j": 5, "q": 3,
    "k": 21, "r": 205, "s": 522, "m": 167, "n": 804, "v1": 456, "v2": 455, "p1": 437, "gd": 90, "gm": 480, "p": 434, "t": 110, "u": 493,
    "v": 430, "w": 101, "x": 307, "y": 31, "z": 419, "za": 480, "zb": 693, "zc": 456, "zd": 27, "ze": 467, "zf": 24,
    "zg": 548, "zh": 172, "zi": 20, "zj": 278, "zk": 571, "zl": 310, "zm": 66, "zn": 71, "sm": 600, "zs": 90, "zt": 60, "zu": 240, "zv": 70, "zw": 30, "zx": 120, "zy": 40, "rs": 60, "hn": 40, "lg": 150, "zz": 300, "ck": 120, "eg": 40, "ej": 300, "bh": 40, "l": 58, "mc": 150, "bt": 900, "yv": 120, "st": 40, "ld": 120, "lc": 90, "lm": 400,
    # Real-app tasks with a strong model service (estimates, seeding and checks included).
    "ra": 150, "rb": 180, "rc": 150, "wa": 240, "wb": 240, "wc": 180,
    "b1": 120, "b2": 180, "b3": 90, "b4": 150, "b5": 180, "b6": 240, "b7": 200, "b8": 180, "b9": 150, "b10": 120,
    "b11": 120, "b12": 90, "b13": 140, "b14": 120, "b15": 110, "b16": 130, "b17": 130, "b18": 120, "b19": 150,
    "b20": 180, "b21": 150, "b22": 120, "b23": 200, "b24": 60, "b25": 90, "b26": 120, "b27": 120, "b28": 80,
    "b29": 150, "b30": 240, "b31": 200, "b32": 180,
}
SHARD_DEFAULT_SECONDS = 300


def shard_keys(keys, shard):
    """The scenario keys one CI machine runs when the list is split over several ("1/3" = the first of three).

    Longest first, each scenario goes to the machine with the least measured time so far, so every machine finishes
    at about the same time; each machine still runs its scenarios in list order (the reboot check stays last). The
    not-scored warm-up "0" runs on every machine."""
    if not shard:
        return set(keys)
    index, count = (int(x) for x in shard.split("/"))
    scored = [k for k in keys if k != "0"]
    load = [0] * count
    mine = set()
    for k in sorted(scored, key=lambda k: (-SHARD_SECONDS.get(k, SHARD_DEFAULT_SECONDS), scored.index(k))):
        m = load.index(min(load))
        load[m] += SHARD_SECONDS.get(k, SHARD_DEFAULT_SECONDS)
        if m == index - 1:
            mine.add(k)
    return mine | ({"0"} if "0" in keys else set())


def main():
    only = set(a.lower() for a in sys.argv[1:]) or set(filter(None, os.environ.get("E2E_ONLY", "").lower().split(",")))
    # The real-app suite runs on its own (E2E_SUITE=apps), or its scenarios by key; the warm-up comes first either way.
    app_keys = {s[0] for s in APP_SCENARIOS}
    apps = os.environ.get("E2E_SUITE", "").strip().lower() == "apps" or bool(only & app_keys)
    # With the suite, phone scenarios named in E2E_ONLY come too (for example lm on the Bench's real model service).
    pool = ([s for s in SCENARIOS if s[0] == "0" or s[0] in only] + APP_SCENARIOS) if os.environ.get("E2E_SUITE", "").strip().lower() == "apps" \
        else SCENARIOS + ([s for s in APP_SCENARIOS if s[0] in only] if apps else [])
    mine = shard_keys([s[0] for s in pool], os.environ.get("E2E_SHARD", "").strip())
    setup()
    if apps:
        install_suite_apps()
    results = []
    gone = None
    # Scenarios not started once this machine's budget is spent fail as "not run", so the summary and scorecard
    # still come out; without it the job's own limit would end it with nothing reported.
    budget_s = float(os.environ.get("E2E_BUDGET_MIN", "0") or 0) * 60
    began = time.time()
    # The job's own limit (timeout-minutes) leaves room for one scenario past the budget: a lengthened wait stops there.
    if budget_s:
        PACE.hard_end = began + budget_s + float(os.environ.get("E2E_GRACE_MIN", "30") or 30) * 60
    for key, title, fn, *flags in pool:
        if key not in mine or (only and key not in only and key != "0"):
            continue
        res = Result(key, title, core=flags[0] if flags else True)
        results.append(res)
        if gone:
            res.check(False, "not run: " + gone)
            continue
        if budget_s and time.time() - began > budget_s:
            res.check(False, f"not run: this machine's {budget_s / 60:.0f}-minute budget was used (speed x{PACE.factor:.1f})")
            log(f"{key}: FAIL; not run, time budget used")
            continue
        try:
            run_one(res, fn)
        except DeviceGone as e:
            gone = str(e)
            res.check(False, gone)
            res.passed = False
            log(f"{key}: FAIL; {gone}. The remaining scenarios cannot run.")
    scorecard(results)
    failed = [r for r in results if r.core and not r.passed and not r.skipped]
    sys.exit(1 if failed else 0)


def run_one(res, fn):
    key = res.key
    log(f"===== {key}. {res.title} =====")
    # A run the previous scenario left going (it timed out) would hold phone control and make this one wait.
    leftover = [r for r in state().get("runs", []) if r.get("active")]
    if leftover:
        log(f"  stopping {len(leftover)} run(s) left from the previous scenario")
        call("stop")
        for _ in range(20):
            time.sleep(3)
            if not any(r.get("active") for r in state().get("runs", [])):
                break
    call("clear")
    # Whatever the last task did to the screen (locked it, left a panel or the shade open), start awake and home.
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")
    sh("cmd statusbar collapse")
    # A timer an earlier task set (x) rings until dismissed, and its heads-up covers the top of every screen.
    if re.search(r"Time.s up", notification_texts()):
        log("  a timer is ringing; dismissing it: " + call("run_tool", json.dumps({"name": "change_alarm", "args": {"action": "dismiss_timer"}}))[:120])
        time.sleep(2)
    sh("input keyevent KEYCODE_HOME")
    if not ensure_accessibility(wait_s=10):
        res.notes.append("accessibility service not connected")
    # Whatever crashed between the last scenario's check and now is reported, not silently cleared.
    try:
        between = crash_log()
    except subprocess.TimeoutExpired:
        between = ""
    if between:
        report_background(key, crash_entries(between), "before this scenario started")
        res.notes.append("note: a crash between scenarios, printed under BACKGROUND CRASH")
    clear_crashes()
    m0 = server_metrics()
    t0 = time.time()
    try:
        fn(res)
    except DeviceGone:
        raise
    except (Exception, SystemExit) as e:  # a harness problem in one scenario must not hide the others
        res.check(False, f"harness error: {type(e).__name__}: {e}")
    res.duration = time.time() - t0
    m1 = server_metrics()
    res.speed = speed(m0, m1)
    PACE.observe(m0, m1)
    try:
        crash = crash_log()
    except subprocess.TimeoutExpired:
        check_device()
        crash = ""
    mine, background = attribute_crashes(crash, time.time() - t0)
    if res.check(not mine, "no crash of ATOM or of a process this scenario started (logcat -b crash)") is False:
        for e in mine:
            print("=====CRASH " + key + "=====")
            # The head carries the exception and the app's own frames; Compose's layout frames follow.
            print("\n".join(e["lines"][:80]))
            print("=====END=====")
    if background:
        report_background(key, background, "during this scenario")
        res.notes.append(f"note: {len(background)} background crash(es) not started by this scenario, printed under BACKGROUND CRASH")
    res.passed = not res.skipped and all(n.startswith("ok: ") for n in res.notes if n.startswith(("ok: ", "FAIL: ")))
    try:
        shot(f"e2e_{key}_end")
    except Exception as e:
        log(f"screenshot failed: {e}")
    log(f"{key}: {res.verdict.split()[0]} in {res.duration:.0f}s; {res.speed}")
    for n in res.notes:
        log("  " + n)
    # Leave the next scenario a clean home chat.
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)


def scorecard(results):
    rows = [("", "Scenario", "Result", "Tool calls", "Time", "Model speed")]
    for r in results:
        tools = ", ".join(r.tools) if r.tools else "-"
        verdict = r.verdict
        rows.append((r.key, r.title, verdict, tools[:70], f"{r.duration:.0f}s", r.speed or "-"))
    widths = [max(len(row[i]) for row in rows) for i in range(len(rows[0]))]
    line = "+".join("-" * (w + 2) for w in widths)
    print("=====SCORECARD=====")
    for i, row in enumerate(rows):
        print(" | ".join(c.ljust(w) for c, w in zip(row, widths)))
        if i == 0:
            print(line)
    print()
    for r in results:
        if not r.passed:
            print(f"{r.key}. {r.title}:")
            for n in r.notes:
                print("    " + n)
    if BACKGROUND_CRASHES:
        print("Background crashes (not caused by the scenario they happened in; full text under BACKGROUND CRASH):")
        for b in BACKGROUND_CRASHES:
            print("    " + b)
    print("=====END=====")
    core = [r for r in results if r.core]
    optional = [r for r in results if not r.core and r.key != "0"]
    skipped = [r for r in results if r.skipped]
    ran = [r for r in core if not r.skipped]
    passed = sum(r.passed for r in ran)
    tally = f"{passed}/{len(ran)} core scenarios passed" + (
        f", {sum(r.passed for r in optional)}/{len(optional)} optional" if optional else ""
    ) + (f", {len(skipped)} skipped (not counted as passed)" if skipped else "")
    if skipped:
        print("Skipped (a check found this device cannot run them; not counted as passed):")
        for r in skipped:
            print(f"    {r.key}. {r.title}: {r.skipped}")
    print(tally)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write("## End-to-end tasks\n\n| | Scenario | Result | Tool calls | Time | Model speed |\n|---|---|---|---|---|---|\n")
            for r in results:
                verdict = r.verdict
                f.write(f"| {r.key} | {r.title} | {verdict} | {', '.join(r.tools) or '-'} | {r.duration:.0f}s | {r.speed or '-'} |\n")
            f.write(f"\n{tally}\n")
            if skipped:
                f.write("\n**Skipped** (a check found this device cannot run them; not counted as passed)\n\n" + "".join(f"- {r.key}. {r.title}: {r.skipped}\n" for r in skipped))
            for r in results:
                if not r.passed and not r.skipped:
                    f.write(f"\n**{r.key}. {r.title}**\n\n" + "".join(f"- {n}\n" for n in r.notes))
            if BACKGROUND_CRASHES:
                f.write("\n**Background crashes** (not caused by the scenario they happened in)\n\n" + "".join(f"- {b}\n" for b in BACKGROUND_CRASHES))
    sys.stdout.flush()


if __name__ == "__main__":
    main()
