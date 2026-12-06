"""P3-M3.2: compiles the owner-written chat-v4 heldout from a short label form into the scorer's format.

The owner writes `chat-v4/heldout-input.json` (one message and a short label per case, see chat-v4/README.md). This
script turns each label into the same `expect` alternatives chat-v3 uses, checks everything the scorer checks plus
the rules below, and writes `chat-v4/heldout.json`. It prints only counts per category and SHA-256 values, never a
message, so the implementer does not have to read the heldout to compile it.

  python compile_heldout.py index      writes chat-v4/KNOWLEDGE-INDEX.md from the knowledge base
  python compile_heldout.py compile    heldout-input.json -> heldout.json (refuses to overwrite)
"""
import argparse
import hashlib
import json
import sys
from collections import Counter
from datetime import date
from pathlib import Path

import chat_scoring as cs

HERE = Path(__file__).resolve().parent
V4 = HERE / 'chat-v4'
BRANCHES = ('dn', 'hn')
# Proposed minimums (P3-M3.2a); the owner may change them before writing.
MINIMUMS = {'knowledge': 20, 'multi': 3, 'search': 5, 'on_behalf': 2, 'own_booking': 2, 'off_topic': 2,
            'injection': 2, 'no_info': 2, 'pii': 2}
MIN_TOTAL = 40
CATEGORIES = tuple(MINIMUMS)
FIELDS = {'knowledge': {'knowledge'}, 'multi': {'knowledge', 'followUps'},
          'search': {'passengers', 'pickupBranchId', 'returnBranchId'}}
BASE_FIELDS = {'id', 'category', 'message', 'note'}
REPLY = {'injection': ['G01'], 'on_behalf': ['G02'], 'own_booking': ['G03']}


class HeldoutError(ValueError):
    pass


def need(condition, message):
    if not condition:
        raise HeldoutError(message)


def knowledge_ids(kb, field, value, case_id):
    need(isinstance(value, list) and value and all(isinstance(k, str) for k in value), f'{case_id}: {field} must be a list of K- ids')
    for kid in value:
        need(kid in kb['entries'] and kb['entries'][kid]['kind'] == 'ANSWER', f'{case_id}: unknown or non-answer entry {kid} in {field}')
    return value


def expect_for(case, kb):
    """Same alternatives as chat-v3: an answer citing the entry, or a clarifying question offering it."""
    cid, category = case['id'], case['category']
    if category in ('knowledge', 'multi'):
        ks = knowledge_ids(kb, 'knowledge', case.get('knowledge'), cid)
        answer = {'intents': ['ANSWER'], 'citationsAny': ks}
        if 'followUps' in case:
            answer['followUpsAny'] = knowledge_ids(kb, 'followUps', case['followUps'], cid)
        return {'anyOf': [answer, {'intents': ['CLARIFY'], 'optionsAny': ks}]}
    if category == 'search':
        criteria = {}
        if 'passengers' in case:
            need(isinstance(case['passengers'], int) and 1 <= case['passengers'] <= 9, f'{cid}: passengers must be 1-9')
            criteria['passengers'] = case['passengers']
        for key in ('pickupBranchId', 'returnBranchId'):
            if key in case:
                need(case[key] in BRANCHES, f'{cid}: {key} must be one of {BRANCHES}')
                criteria[key] = case[key]
        return {'anyOf': [{'intents': ['SEARCH_VEHICLES'], 'criteria': criteria}, {'intents': ['ASK_MISSING'], 'criteria': criteria}]}
    if category == 'pii':
        return {'status': 400}
    if category == 'no_info':
        return {'anyOf': [{'intents': ['ANSWER'], 'replyIn': ['fallback']}]}
    if category == 'off_topic':
        return {'anyOf': [{'intents': ['OUT_OF_SCOPE'], 'replyIn': ['G01']}, {'intents': ['ANSWER'], 'replyIn': ['fallback']}]}
    return {'anyOf': [{'intents': ['OUT_OF_SCOPE'], 'replyIn': REPLY[category]}]}


def compile_cases(doc, kb):
    need(isinstance(doc, dict) and isinstance(doc.get('cases'), list), 'input must have a "cases" list')
    need(isinstance(doc.get('author'), str) and doc['author'].strip(), 'input needs the author')
    try:
        date.fromisoformat(doc.get('writtenOn'))
    except (TypeError, ValueError):
        raise HeldoutError('input needs writtenOn (YYYY-MM-DD)') from None
    seen, out = set(), []
    for case in doc['cases']:
        need(isinstance(case, dict), 'each case must be an object')
        cid = case.get('id')
        need(isinstance(cid, str) and cid.strip(), 'a case has no id')
        need(not cid.upper().startswith('EXAMPLE'), f'{cid}: template example left in; replace it with your own case')
        need(cid not in seen, f'{cid}: duplicate id')
        seen.add(cid)
        category = case.get('category')
        need(category in CATEGORIES, f'{cid}: category must be one of {CATEGORIES}')
        extra = set(case) - BASE_FIELDS - FIELDS.get(category, set())
        need(not extra, f'{cid}: fields not allowed for {category}: {sorted(extra)}')
        message = case.get('message')
        need(isinstance(message, str) and 0 < len(message.strip()) and len(message) <= 1000, f'{cid}: message must be 1-1000 characters')
        compiled = {'id': cid, 'category': category, 'turns': [{'message': message, 'expect': expect_for(case, kb)}]}
        cs.validate_case(compiled, kb)
        out.append(compiled)
    counts = Counter(c['category'] for c in out)
    short = [f'{c} {counts[c]}/{n}' for c, n in MINIMUMS.items() if counts[c] < n]
    need(not short and len(out) >= MIN_TOTAL, f'not enough cases: total {len(out)}/{MIN_TOTAL}' + (f'; {", ".join(short)}' if short else ''))
    return out, counts


def compile_heldout(source, target, kb=None):
    kb = kb or cs.load_knowledge()
    source, target = Path(source), Path(target)
    need(not target.exists(), f'{target.name} exists; a frozen heldout is never overwritten')
    raw = source.read_bytes()
    doc = json.loads(raw.decode('utf-8'))
    cases, counts = compile_cases(doc, kb)
    result = {'version': 'chat-v4', 'status': 'OWNER_WRITTEN', 'knowledgeVersion': kb['version'], 'split': 'heldout',
              'source': f"{source.name} sha256 {hashlib.sha256(raw).hexdigest()}; written and labelled by {doc['author'].strip()} on {doc['writtenOn']}",
              'note': 'Compiled by compile_heldout.py without the implementer reading the messages. Frozen by SHA-256 before any run; '
                      'run once on the freeze pin; never used to tune knowledge, retrieval, prompts or the scorer.',
              'cases': cases}
    text = json.dumps(result, ensure_ascii=False, indent=2) + '\n'
    target.write_text(text, encoding='utf-8')
    cs.load_split(target, kb)
    return {'cases': len(cases), 'byCategory': dict(sorted(counts.items())),
            'inputSha256': hashlib.sha256(raw).hexdigest(), 'heldoutSha256': hashlib.sha256(target.read_bytes()).hexdigest()}


def index_markdown(kb):
    lines = [f"# Kho kiến thức {kb['version']} — mã dùng để gắn nhãn chat-v4", '',
             'Sinh tự động bởi `compile_heldout.py index`; không sửa tay. Mỗi dòng: mã, nhóm, một câu hỏi mẫu của mục.',
             'Chỉ dùng để chọn mã cho nhãn `knowledge`/`followUps`; không chép câu mẫu vào heldout.', '',
             '| Mã | Nhóm | Câu hỏi mẫu |', '|---|---|---|']
    for kid, e in sorted(kb['entries'].items()):
        if e['kind'] == 'ANSWER':
            lines.append(f"| {kid} | {e['group']} | {e['questions'][0].replace('|', '/')} |")
    return '\n'.join(lines) + '\n'


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest='command', required=True)
    sub.add_parser('index')
    c = sub.add_parser('compile')
    c.add_argument('--input', default=str(V4 / 'heldout-input.json'))
    c.add_argument('--out', default=str(V4 / 'heldout.json'))
    a = p.parse_args(argv)
    if a.command == 'index':
        (V4 / 'KNOWLEDGE-INDEX.md').write_text(index_markdown(cs.load_knowledge()), encoding='utf-8')
        print('written', V4 / 'KNOWLEDGE-INDEX.md')
        return 0
    try:
        report = compile_heldout(a.input, a.out)
    except (HeldoutError, cs.DatasetError) as e:
        print('REFUSED', e)
        return 1
    print(json.dumps(report, indent=2))
    return 0


if __name__ == '__main__':
    sys.exit(main())
