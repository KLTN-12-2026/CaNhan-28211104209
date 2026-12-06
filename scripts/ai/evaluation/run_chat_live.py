"""RT-G2: ask prepared chat cases once through AiChatEvaluationIT with the chosen chat provider.

  python -X utf8 scripts/ai/evaluation/run_chat_live.py --provider qwen --model qwen3:8b --dir <prepared dir>
  python -X utf8 scripts/ai/evaluation/run_chat_live.py --provider gemini --pace-ms 9000 --dir <prepared dir> \
      --key-env-file backend/.env.local

chat-v6, chat-v7 and chat-v8 need --branch-names website (their READMEs). <prepared dir> comes from `run_chat_evaluation.py prepare` (cases.json); this writes observations.json and maven.log
there, then `run_chat_evaluation.py score --dir <prepared dir>` scores it. For Gemini only the GEMINI_API_KEY line of
the env file is read, and only into the Maven child's environment: it is never printed, logged or written to a file.
Qwen needs a local Ollama already serving the model; this script starts and stops nothing but Maven.
"""
import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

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


def maven_command(provider, cases, output, pace_ms, model, mvnw, branch_names='fixture'):
    if provider not in ('qwen', 'gemini'):
        raise SystemExit('provider is qwen or gemini')
    if not 0 <= pace_ms <= 60000:
        raise SystemExit('pace-ms is 0..60000')
    if branch_names not in ('fixture', 'website'):
        raise SystemExit('branch-names is fixture or website')
    cmd = [mvnw, '-B', '-ntp', '-Dtest=AiChatEvaluationIT', '-Dsurefire.failIfNoSpecifiedTests=false',
           f'-Dai.chat.cases={cases}', f'-Dai.chat.output={output}', f'-Dai.chat.paceMs={pace_ms}',
           f'-Dapp.ai-chat-provider={provider}', f'-Dai.chat.branchNames={branch_names}']
    if provider == 'qwen':
        cmd.append(f'-Dai.eval.model={model}')
    return cmd + ['test']


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument('--provider', required=True, choices=['qwen', 'gemini'])
    p.add_argument('--dir', required=True)
    p.add_argument('--model', default='qwen3:8b', help='Qwen tag (qwen only)')
    p.add_argument('--pace-ms', type=int, default=0)
    p.add_argument('--branch-names', default='fixture', choices=['fixture', 'website'],
                   help='website for chat-v6/v7/v8: the H2 branches carry the website names')
    p.add_argument('--key-env-file', help='env file holding GEMINI_API_KEY (gemini only)')
    p.add_argument('--java-home', default='E:/Tools/Java/jdk-21.0.12.1+1')
    a = p.parse_args(argv)
    d = Path(a.dir).resolve()
    if not d.is_relative_to(REPO / '.runtime') or not (d / 'cases.json').is_file():
        raise SystemExit('a prepared .runtime directory with cases.json is required')
    out = d / 'observations.json'
    if out.exists():
        raise SystemExit('observations.json already exists; prepare a new directory')
    env = {k: v for k, v in os.environ.items() if not k.startswith(('SPRING_', 'GEMINI_', 'AI_CHAT_', 'QWEN_'))}
    env.update(KDRIVE_EVAL_LIVE='1', JAVA_HOME=a.java_home)
    if a.provider == 'gemini':
        if not a.key_env_file:
            raise SystemExit('gemini needs --key-env-file')
        env['GEMINI_API_KEY'] = gemini_key(a.key_env_file)
    elif a.key_env_file:
        raise SystemExit('--key-env-file is for gemini only')
    mvnw = str(REPO / 'backend' / ('mvnw.cmd' if os.name == 'nt' else 'mvnw'))
    cmd = maven_command(a.provider, (d / 'cases.json').as_posix(), out.as_posix(), a.pace_ms, a.model, mvnw, a.branch_names)
    with (d / 'maven.log').open('wb') as log:
        r = subprocess.run(cmd, cwd=REPO / 'backend', env=env, stdout=log, stderr=subprocess.STDOUT)
    print(f'provider={a.provider} exit={r.returncode} observations={out.exists()}')
    return r.returncode


if __name__ == '__main__':
    sys.exit(main())
