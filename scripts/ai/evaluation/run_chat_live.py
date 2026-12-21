"""RT-G2: ask prepared chat cases once through AiChatEvaluationIT with the chat provider (Gemini).

  python -X utf8 scripts/ai/evaluation/run_chat_live.py --provider gemini --pace-ms 9000 --dir <prepared dir> \
      --key-env-file backend/.env.local --max-gemini-requests 30 --budget-purpose AICI-X-20261216

AICI (15/12/2026): --max-gemini-requests N is required. It is reserved first in the cross-process ledger
(ai_state.py; refused past the Pacific-day cap, never refunded) and passed as -Dapp.gemini-daily-limit=N, so the
backend in the Maven child refuses its N+1th Gemini permit (ask, confirm and 503 retries alike). --timeout-min stops
the Maven process tree after that many minutes.

chat-v6 to chat-v9 need --branch-names website (their READMEs). <prepared dir> comes from `run_chat_evaluation.py prepare` (cases.json); this writes observations.json and maven.log
there, then `run_chat_evaluation.py score --dir <prepared dir>` scores it. For Gemini only the GEMINI_API_KEY line of
the env file is read, and only into the Maven child's environment: it is never printed, logged or written to a file.
RM-QWEN (05/12/2026): the local Qwen provider was removed, so gemini is the only provider; this script starts and
stops nothing but Maven.
"""
import argparse
import os
import signal
import re
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ai_state  # noqa: E402

REPO = Path(__file__).resolve().parents[3]
KEY_LINE = re.compile(r'^\s*(?:export\s+)?GEMINI_API_KEY\s*=(.*)$')


def gemini_key(env_file):
    """The GEMINI_API_KEY value of an env file; other lines are not kept."""
    values = []
    for line in Path(env_file).read_text(encoding='utf-8').splitlines():
        m = KEY_LINE.match(line)
        if m:
            values.append(m.group(1).strip().strip('"').strip("'"))
    if len(values) != 1 or not values[0]:
        raise SystemExit('GEMINI_API_KEY must appear exactly once, non-empty, in the env file')
    return values[0]


def maven_command(provider, cases, output, pace_ms, mvnw, branch_names='fixture', max_requests=None):
    if not isinstance(max_requests, int) or isinstance(max_requests, bool) or max_requests < 1:
        raise SystemExit('max-gemini-requests is a positive integer (0 means do not run)')
    if provider != 'gemini':
        raise SystemExit('provider is gemini')
    if not 0 <= pace_ms <= 60000:
        raise SystemExit('pace-ms is 0..60000')
    if branch_names not in ('fixture', 'website'):
        raise SystemExit('branch-names is fixture or website')
    cmd = [mvnw, '-B', '-ntp', '-Dtest=AiChatEvaluationIT', '-Dsurefire.failIfNoSpecifiedTests=false',
           f'-Dai.chat.cases={cases}', f'-Dai.chat.output={output}', f'-Dai.chat.paceMs={pace_ms}',
           f'-Dapp.ai-chat-provider={provider}', f'-Dai.chat.branchNames={branch_names}',
           f'-Dapp.gemini-daily-limit={max_requests}']
    return cmd + ['test']


def kill_tree(proc):
    """Stops the Maven wrapper and the JVMs it started (only this process tree)."""
    if os.name == 'nt':
        subprocess.run(['taskkill', '/T', '/F', '/PID', str(proc.pid)], capture_output=True)
    else:
        os.killpg(proc.pid, signal.SIGKILL)


def run_bounded(cmd, cwd, env, log, timeout_s):
    """Runs cmd; past timeout_s the whole tree is stopped and None is returned."""
    extra = {'creationflags': subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == 'nt' else {'start_new_session': True}
    proc = subprocess.Popen(cmd, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT, **extra)
    try:
        return proc.wait(timeout=timeout_s)
    except subprocess.TimeoutExpired:
        kill_tree(proc)
        proc.wait()
        return None


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument('--provider', required=True, choices=['gemini'])
    p.add_argument('--dir', required=True)
    p.add_argument('--pace-ms', type=int, default=0)
    p.add_argument('--branch-names', default='fixture', choices=['fixture', 'website'],
                   help='website for chat-v6/v7/v8/v9: the H2 branches carry the website names')
    p.add_argument('--key-env-file', help='env file holding GEMINI_API_KEY (gemini only)')
    p.add_argument('--java-home', default='E:/Tools/Java/jdk-21.0.12.1+1')
    p.add_argument('--max-gemini-requests', type=int, required=True,
                   help='Gemini permits this run may use; reserved in the ledger first')
    p.add_argument('--budget-purpose', required=True, help='task code recorded in the ledger')
    p.add_argument('--day-cap', type=int, default=ai_state.DEFAULT_DAY_CAP)
    p.add_argument('--ledger', default=str(ai_state.LEDGER))
    p.add_argument('--timeout-min', type=int, default=30)
    a = p.parse_args(argv)
    if a.max_gemini_requests < 1:
        raise SystemExit('max-gemini-requests 0: nothing to run')
    if not 1 <= a.timeout_min <= 240:
        raise SystemExit('timeout-min is 1..240')
    d = Path(a.dir).resolve()
    if not d.is_relative_to(REPO / '.runtime') or not (d / 'cases.json').is_file():
        raise SystemExit('a prepared .runtime directory with cases.json is required')
    out = d / 'observations.json'
    if out.exists():
        raise SystemExit('observations.json already exists; prepare a new directory')
    env = {k: v for k, v in os.environ.items() if not k.startswith(('SPRING_', 'GEMINI_', 'AI_CHAT_', 'QWEN_'))}
    env.update(KDRIVE_EVAL_LIVE='1', JAVA_HOME=a.java_home)
    if not a.key_env_file:
        raise SystemExit('gemini needs --key-env-file')
    mvnw = str(REPO / 'backend' / ('mvnw.cmd' if os.name == 'nt' else 'mvnw'))
    cmd = maven_command(a.provider, (d / 'cases.json').as_posix(), out.as_posix(), a.pace_ms, mvnw, a.branch_names,
                        a.max_gemini_requests)
    left = ai_state.minutes_to_pacific_midnight()
    if left <= a.timeout_min:
        raise SystemExit(f'the run could cross Pacific midnight in {left:.0f} min, where the backend limit restarts at 0; '
                         'start after midnight or lower --timeout-min')
    key = gemini_key(a.key_env_file)
    entry, total = ai_state.reserve(Path(a.ledger), a.max_gemini_requests, a.budget_purpose, a.day_cap)
    print(f'reserved {entry["requests"]} Gemini permits as {entry["id"]}; Pacific day total {total}/{a.day_cap}')
    env['GEMINI_API_KEY'] = key
    with (d / 'maven.log').open('wb') as log:
        code = run_bounded(cmd, REPO / 'backend', env, log, a.timeout_min * 60)
    if code is None:
        print(f'provider={a.provider} TIMEOUT after {a.timeout_min} min; process tree stopped; observations={out.exists()}')
        return 124
    print(f'provider={a.provider} exit={code} observations={out.exists()} cap={a.max_gemini_requests}')
    return code


if __name__ == '__main__':
    sys.exit(main())
