"""P8-MODEL live measure: runs ChatQualityWishesLiveIT against the real Gemini chat model on the locked P8
held-out sets. The key is read from the given env file by run_chat_live.gemini_key and handed only to the Maven
child process; it is never printed. Output goes to a new .runtime directory."""
import argparse
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from run_chat_live import gemini_key  # noqa: E402

REPO = Path(__file__).resolve().parents[3]


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument('--dir', required=True, help='new directory under .runtime')
    p.add_argument('--key-env-file', required=True)
    p.add_argument('--sets', default='chat-p8-v2,chat-p8-v3')
    p.add_argument('--pace-ms', type=int, default=5500)
    p.add_argument('--ids', default='', help='only these case ids (comma separated)')
    p.add_argument('--java-home', default='E:/Tools/Java/jdk-21.0.12.1+1')
    a = p.parse_args(argv)
    d = Path(a.dir).resolve()
    if not d.is_relative_to(REPO / '.runtime') or d.exists():
        raise SystemExit('a new directory under .runtime is required')
    if not 0 <= a.pace_ms <= 60000:
        raise SystemExit('pace-ms is 0..60000')
    d.mkdir(parents=True)
    env = {k: v for k, v in os.environ.items() if not k.startswith(('SPRING_', 'GEMINI_', 'AI_CHAT_', 'QWEN_'))}
    env.update(KDRIVE_EVAL_LIVE='1', JAVA_HOME=a.java_home, GEMINI_API_KEY=gemini_key(a.key_env_file))
    mvnw = str(REPO / 'backend' / ('mvnw.cmd' if os.name == 'nt' else 'mvnw'))
    cmd = [mvnw, '-o', '-B', '-ntp', '-Dtest=ChatQualityWishesLiveIT', '-Dsurefire.failIfNoSpecifiedTests=false',
           f'-Dp8.output={d.as_posix()}', f'-Dp8.sets={a.sets}', f'-Dp8.paceMs={a.pace_ms}', f'-Dp8.ids={a.ids}', 'test']
    with (d / 'maven.log').open('wb') as log:
        r = subprocess.run(cmd, cwd=REPO / 'backend', env=env, stdout=log, stderr=subprocess.STDOUT)
    print(f'exit={r.returncode} report={(d / "report.md").exists()}')
    return r.returncode


if __name__ == '__main__':
    sys.exit(main())
