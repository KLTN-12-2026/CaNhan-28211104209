"""AICI (skill kltn-ai-continuous-improvement): source drift check and the cross-process Gemini budget ledger.

  python -X utf8 scripts/ai/evaluation/ai_state.py drift [--write]
  python -X utf8 scripts/ai/evaluation/ai_state.py ledger show
  python -X utf8 scripts/ai/evaluation/ai_state.py ledger reserve --requests N --purpose CODE [--day-cap 150]

drift hashes the AI sources (line endings folded, so a CRLF-only change is not a drift) and the app.ai-*/app.gemini-*
lines of application.yml except the key, and compares them with the marker line in CURRENT_STATE.md. ledger keeps
every reservation of Gemini requests per Pacific day (the day Google and GeminiDailyLimit reset on), across processes;
a reservation is never given back. Only stdlib; reads no env or secret file.
"""
import argparse
import datetime as dt
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path
from zoneinfo import ZoneInfo

REPO = Path(__file__).resolve().parents[3]
MEMORY = REPO / '.local' / 'internal-docs' / 'ai-improvement'
STATE = MEMORY / 'CURRENT_STATE.md'
LEDGER = MEMORY / 'BUDGET_LEDGER.json'
PACIFIC = ZoneInfo('America/Los_Angeles')
DEFAULT_DAY_CAP = 150
SOURCES = (
    'backend/src/main/java/com/carrental/modules/ai',
    'backend/src/test/java/com/carrental/AiChatEvaluationIT.java',
    'scripts/ai/evaluation/run_chat_live.py',
    'scripts/ai/evaluation/run_chat_evaluation.py',
    'scripts/ai/evaluation/chat_scoring.py',
    'backend/src/main/resources/ai',
    'frontend/src/components/ai',
    'frontend/src/utils/assistant.js',
    'frontend/src/utils/assistantChat.js',
)
CONFIG = 'backend/src/main/resources/application.yml'
CONFIG_LINE = re.compile(r'^\s*((?:ai|gemini)-[a-z0-9-]+):\s*(.+?)\s*$')
MARKER = re.compile(r'<!-- ai-state: (\{.*\}) -->')


def config_values(text):
    """The app.ai-*/app.gemini-* settings of application.yml, without the API key."""
    out = {}
    for line in text.splitlines():
        m = CONFIG_LINE.match(line)
        if m and 'api-key' not in m.group(1):
            out[m.group(1)] = m.group(2)
    return out


def source_files(root):
    files = []
    for rel in SOURCES:
        p = root / rel
        if p.is_file():
            files.append(p)
        elif p.is_dir():
            files.extend(f for f in p.rglob('*') if f.is_file() and '__pycache__' not in f.parts)
    return sorted(files, key=lambda f: f.relative_to(root).as_posix())


def fingerprint(root=REPO):
    h = hashlib.sha256()
    files = source_files(root)
    for f in files:
        h.update(f.relative_to(root).as_posix().encode() + b'\0')
        h.update(f.read_bytes().replace(b'\r\n', b'\n') + b'\0')
    cfg = config_values((root / CONFIG).read_text(encoding='utf-8'))
    h.update(json.dumps(cfg, sort_keys=True).encode())
    return {'fingerprint': h.hexdigest()[:16], 'files': len(files), 'config': cfg}


def head(root=REPO):
    r = subprocess.run(['git', 'rev-parse', '--short', 'HEAD'], cwd=root, capture_output=True, text=True)
    return r.stdout.strip() or None


def read_marker(state):
    if not state.is_file():
        return None
    m = MARKER.search(state.read_text(encoding='utf-8'))
    return json.loads(m.group(1)) if m else None


def compare(saved, now):
    """FROZEN, NO_BASELINE or DRIFT with the changed parts."""
    if saved is None:
        return 'NO_BASELINE', []
    changes = []
    if saved.get('fingerprint') != now['fingerprint']:
        changes.append('source')
    old, new = saved.get('config', {}), now['config']
    for k in sorted(set(old) | set(new)):
        if old.get(k) != new.get(k):
            changes.append(f'config {k}: {old.get(k)} -> {new.get(k)}')
    return ('DRIFT' if changes else 'FROZEN'), changes


def write_marker(state, now, sha):
    line = '<!-- ai-state: ' + json.dumps({**now, 'head': sha}, sort_keys=True, ensure_ascii=False) + ' -->'
    raw = state.read_bytes() if state.is_file() else b''
    nl = '\r\n' if b'\r\n' in raw else '\n'
    text = raw.decode('utf-8')
    text = MARKER.sub(lambda _: line, text, count=1) if MARKER.search(text) else line + nl + text
    state.parent.mkdir(parents=True, exist_ok=True)
    state.write_bytes(text.encode('utf-8'))


def pacific_day(now=None):
    now = now or dt.datetime.now(dt.timezone.utc)
    return now.astimezone(PACIFIC).date().isoformat()


def minutes_to_pacific_midnight(now=None):
    """Minutes until GeminiDailyLimit and Google start a new day; a run must end before that."""
    now = (now or dt.datetime.now(dt.timezone.utc)).astimezone(PACIFIC)
    nxt = dt.datetime.combine(now.date() + dt.timedelta(days=1), dt.time(0), tzinfo=PACIFIC)
    return (nxt - now).total_seconds() / 60


def load_ledger(path):
    if not path.is_file():
        return {'reservations': []}
    data = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(data.get('reservations'), list):
        raise SystemExit(f'ledger {path} is malformed; fix it by hand, nothing was reserved')
    return data


def used_on(data, day):
    return sum(r['requests'] for r in data['reservations'] if r['day'] == day)


def reserve(path, requests, purpose, day_cap=DEFAULT_DAY_CAP, now=None):
    """Adds a reservation or refuses (SystemExit) when it would pass the day cap. Never refunds."""
    if not isinstance(requests, int) or requests < 1:
        raise SystemExit('requests must be a positive integer; 0 means do not run')
    if not purpose or not re.fullmatch(r'[A-Za-z0-9._-]{1,60}', purpose):
        raise SystemExit('purpose is a task code such as AICI-MULTI-20261216')
    if day_cap < 1:
        raise SystemExit('day cap must be positive')
    now = now or dt.datetime.now(dt.timezone.utc)
    day = pacific_day(now)
    data = load_ledger(path)
    used = used_on(data, day)
    if used + requests > day_cap:
        raise SystemExit(f'BUDGET_STOP: {used} reserved on Pacific day {day}; {requests} more would pass the cap {day_cap}')
    entry = {'id': f'{day}-{len(data["reservations"]) + 1}', 'day': day, 'requests': requests, 'purpose': purpose,
             'at': now.astimezone(dt.timezone.utc).isoformat(timespec='seconds')}
    data['reservations'].append(entry)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix('.tmp')
    tmp.write_text(json.dumps(data, indent=1, ensure_ascii=False), encoding='utf-8')
    tmp.replace(path)
    return entry, used + requests


def main(argv=None):
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest='cmd', required=True)
    d = sub.add_parser('drift')
    d.add_argument('--write', action='store_true', help='record the current fingerprint in CURRENT_STATE.md')
    d.add_argument('--state', default=str(STATE))
    lg = sub.add_parser('ledger')
    lg.add_argument('action', choices=['show', 'reserve'])
    lg.add_argument('--requests', type=int)
    lg.add_argument('--purpose')
    lg.add_argument('--day-cap', type=int, default=DEFAULT_DAY_CAP)
    lg.add_argument('--ledger', default=str(LEDGER))
    a = p.parse_args(argv)
    if a.cmd == 'drift':
        now, state = fingerprint(), Path(a.state)
        status, changes = compare(read_marker(state), now)
        print(f'{status} fingerprint={now["fingerprint"]} files={now["files"]} head={head()}')
        for c in changes:
            print(f'  changed: {c}')
        if a.write:
            write_marker(state, now, head())
            print(f'recorded in {state}')
            return 0
        return {'FROZEN': 0, 'DRIFT': 1, 'NO_BASELINE': 2}[status]
    path = Path(a.ledger)
    if a.action == 'show':
        data, day = load_ledger(path), pacific_day()
        print(f'Pacific day {day}: reserved {used_on(data, day)} of cap {a.day_cap}')
        for r in data['reservations'][-10:]:
            print(f'  {r["id"]} {r["requests"]} {r["purpose"]} {r["at"]}')
        return 0
    entry, total = reserve(path, a.requests, a.purpose, a.day_cap)
    print(f'reserved {entry["requests"]} as {entry["id"]} ({entry["purpose"]}); day total {total}/{a.day_cap}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
