"""P3-M3.1 freeze pin: records exactly what an AI measurement ran on, and checks that nothing pinned has moved.

`create` writes a JSON pin with the git HEAD, the SHA-256 of every file in each pinned group (source, prompts,
config, catalog, dataset, thresholds), the local Ollama model manifest with its layer digests, and optionally the
OSRM graph manifest. It refuses an existing pin and a working tree whose tracked pinned files are modified, so a pin
always describes a commit. `check` recomputes the same groups and lists every file that was added, removed or
changed; it exits 1 on any drift. A later commit that only touches files outside the groups (reports, docs) still
passes, which is what lets the frozen evaluation be run and reported without re-freezing.

The model is pinned by its manifest and layer digests, not by re-hashing the multi-GB weight blob. Nothing here is
a certificate: the pin states inputs, the evaluation evidence states results.

Usage:
  python scripts/ai/freeze_pin.py create --out .runtime/<run>/FREEZE-PIN.json [--graph-manifest <json>]
  python scripts/ai/freeze_pin.py check --pin .runtime/<run>/FREEZE-PIN.json
"""
import argparse
import hashlib
import json
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

SCHEMA = 'kdrive-freeze-pin-v1'
REPO = Path(__file__).resolve().parents[2]
AI = 'backend/src/main/java/com/carrental/modules/ai'
GROUPS = {
    'source': ['backend/src/main', 'backend/pom.xml', 'frontend/src', 'frontend/package.json', 'frontend/package-lock.json'],
    'prompts': [AI + '/chat/ChatPromptBuilder.java', AI + '/chat/QwenChatModel.java',
                AI + '/parser/QwenCriteriaParser.java', AI + '/parser/CriteriaExtractionContract.java'],
    # G2 moved the criteria prompts into CriteriaExtractionContract; G3 removed the Qwen itinerary planner.
    'config': ['backend/src/main/resources/application.yml'],
    'catalog': ['backend/src/main/resources/ai/kdrive-knowledge.json', 'scripts/ai/locations-pilot.json',
                'backend/src/main/java/com/carrental/config/DemoSeed.java'],
    'dataset': ['scripts/ai/evaluation'],
    'thresholds': ['scripts/ai/evaluation/latency-thresholds.json'],
}
SKIP_PARTS = {'__pycache__', 'node_modules', 'target', 'dist'}
DEFAULT_MODEL = 'qwen3:4b'


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def files_of(root, entry):
    path = root / entry
    if path.is_file():
        return [path]
    if not path.is_dir():
        raise SystemExit('pinned path missing: ' + entry)
    return sorted(p for p in path.rglob('*') if p.is_file() and not SKIP_PARTS & set(p.relative_to(root).parts))


def hash_groups(root, groups):
    out = {}
    for name, entries in groups.items():
        files = {}
        for entry in entries:
            for f in files_of(root, entry):
                files[f.relative_to(root).as_posix()] = sha256(f)
        listing = ''.join(k + '\0' + v + '\n' for k, v in sorted(files.items()))
        out[name] = {'entries': entries, 'fileCount': len(files),
                     'digest': hashlib.sha256(listing.encode('utf-8')).hexdigest(), 'files': dict(sorted(files.items()))}
    return out


def git(root, *args):
    return subprocess.run(['git', '-C', str(root), *args], capture_output=True, text=True, check=True).stdout


def dirty_pinned(root, groups):
    """Tracked pinned files that differ from HEAD (staged or not). Untracked files are hashed but never block."""
    entries = [e for es in groups.values() for e in es]
    changed = git(root, 'status', '--porcelain', '--untracked-files=no', '--', *entries)
    return [line[3:] for line in changed.splitlines() if line.strip()]


def models_dir(value):
    if value:
        return Path(value)
    env = os.environ.get('OLLAMA_MODELS')
    return Path(env) if env else Path.home() / '.ollama' / 'models'


def model_pin(models, name):
    repo, _, tag = name.partition(':')
    manifest = models / 'manifests' / 'registry.ollama.ai' / 'library' / repo / (tag or 'latest')
    if not manifest.is_file():
        raise SystemExit('model manifest missing for ' + name + ' under ' + str(models))
    data = json.loads(manifest.read_text(encoding='utf-8'))
    layers = {layer['mediaType'].rsplit('.', 1)[-1]: {'digest': layer['digest'], 'size': layer['size']}
              for layer in data.get('layers', [])}
    if 'model' not in layers or not layers['model']['digest'].startswith('sha256:'):
        raise SystemExit('model manifest has no weight layer: ' + name)
    return {'name': name, 'manifestSha256': sha256(manifest), 'layers': dict(sorted(layers.items()))}


def graph_pin(path):
    if not path:
        return None
    p = Path(path)
    if not p.is_file():
        raise SystemExit('graph manifest missing: ' + str(path))
    return {'manifest': p.as_posix(), 'manifestSha256': sha256(p)}


def build(root, groups, models, model_name, graph):
    return {'groups': hash_groups(root, groups), 'model': model_pin(models, model_name), 'graph': graph_pin(graph)}


def create(args, root=REPO, groups=GROUPS):
    out = Path(args.out)
    if out.exists():
        raise SystemExit('pin exists: ' + str(out))
    dirty = dirty_pinned(root, groups)
    if dirty:
        raise SystemExit('pinned files modified, commit first: ' + ', '.join(dirty))
    body = build(root, groups, models_dir(args.ollama_models), args.model, args.graph_manifest)
    pin = {'schemaVersion': SCHEMA, 'createdAt': datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'),
           'head': git(root, 'rev-parse', 'HEAD').strip(),
           'inputs': {'model': args.model, 'ollamaModels': str(models_dir(args.ollama_models)), 'graphManifest': args.graph_manifest},
           **body}
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(pin, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('pinned', pin['head'], {k: v['fileCount'] for k, v in pin['groups'].items()})
    return pin


def drift(pin, now):
    found = []
    for name, group in pin['groups'].items():
        old, new = group['files'], now['groups'][name]['files']
        found += [f'{name}: changed {p}' for p in sorted(old.keys() & new.keys()) if old[p] != new[p]]
        found += [f'{name}: removed {p}' for p in sorted(old.keys() - new.keys())]
        found += [f'{name}: added {p}' for p in sorted(new.keys() - old.keys())]
    if pin['model'] != now['model']:
        found.append('model: manifest or layers changed for ' + pin['model']['name'])
    if pin['graph'] != now['graph']:
        found.append('graph: manifest changed')
    return found


def check(args, root=REPO):
    pin = json.loads(Path(args.pin).read_text(encoding='utf-8'))
    if pin.get('schemaVersion') != SCHEMA:
        raise SystemExit('unknown pin schema')
    inputs = pin['inputs']
    groups = {name: g['entries'] for name, g in pin['groups'].items()}
    now = build(root, groups, Path(inputs['ollamaModels']), inputs['model'], inputs['graphManifest'])
    found = drift(pin, now)
    head = git(root, 'rev-parse', 'HEAD').strip()
    print('pin head', pin['head'], '| current head', head)
    for line in found:
        print('DRIFT', line)
    print('FROZEN' if not found else f'DRIFT {len(found)}')
    return 0 if not found else 1


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest='command', required=True)
    c = sub.add_parser('create')
    c.add_argument('--out', required=True)
    c.add_argument('--model', default=DEFAULT_MODEL)
    c.add_argument('--ollama-models')
    c.add_argument('--graph-manifest')
    k = sub.add_parser('check')
    k.add_argument('--pin', required=True)
    a = p.parse_args(argv)
    if a.command == 'create':
        create(a)
        return 0
    return check(a)


if __name__ == '__main__':
    sys.exit(main())
