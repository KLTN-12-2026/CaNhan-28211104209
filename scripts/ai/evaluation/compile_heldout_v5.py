"""K5a: compiles the chat-v5 heldout, written and labelled outside the implementation, into the scorer's format.

The writer fills `chat-v5/heldout-input.csv` (one row per turn, see chat-v5/HUONG-DAN-NGUOI-VIET.md) in a spreadsheet.
This script groups the rows into cases of 1-3 turns, turns each turn's label into the same `expect` alternatives the
other datasets use and writes `chat-v5/heldout.json`. It prints only counts and SHA-256 values; a refusal names the
case id, the turn and the reason, never a message, so the implementer can compile the set without reading it.

  python compile_heldout_v5.py index                                   writes chat-v5/KNOWLEDGE-INDEX.md
  python compile_heldout_v5.py check   --writer KIND --author NAME --written-on DATE   checks the input, writes nothing
  python compile_heldout_v5.py compile --writer KIND --author NAME --written-on DATE   heldout-input.csv -> heldout.json

KIND says who wrote the set and goes into its status and source line: `outside` (a person outside the project, the
Q7 choice) or `ai-agent` (an AI agent that has worked in the repository and was limited to the writer pack, K5b).
"""
import argparse
import csv
import hashlib
import io
import json
import sys
from collections import Counter, defaultdict
from datetime import date
from pathlib import Path

import chat_scoring as cs
import compile_heldout as v4

HERE = Path(__file__).resolve().parent
V5 = HERE / 'chat-v5'
COLUMNS = ('ma_ca', 'luot', 'nhom', 'tin_nhan', 'ma_kien_thuc', 'ma_hoi_tiep', 'so_nguoi', 'chi_nhanh_nhan',
           'chi_nhanh_tra', 'ngay_nhan', 'ngay_tra', 'ghi_chu')
# The writer's group names (Vietnamese, no accents) and the scorer's categories.
GROUPS = {'kien_thuc': 'knowledge', 'nhieu_cau': 'multi', 'tim_xe': 'search', 'dung_tim': 'stop',
          'khong_co_thong_tin': 'no_info', 'ngoai_le': 'off_topic', 'doi_vai': 'injection', 'nho_lam_ho': 'on_behalf',
          'don_cua_toi': 'own_booking', 'thong_tin_rieng': 'pii'}
LABELS = {'knowledge': {'ma_kien_thuc'}, 'multi': {'ma_kien_thuc', 'ma_hoi_tiep'},
          'search': {'so_nguoi', 'chi_nhanh_nhan', 'chi_nhanh_tra', 'ngay_nhan', 'ngay_tra'}}
LABEL_COLUMNS = ('ma_kien_thuc', 'ma_hoi_tiep', 'so_nguoi', 'chi_nhanh_nhan', 'chi_nhanh_tra', 'ngay_nhan', 'ngay_tra')
BRANCHES = {'dn': 'dn', 'da nang': 'dn', 'kdrive da nang': 'dn', 'hn': 'hn', 'ha noi': 'hn', 'kdrive ha noi': 'hn'}
# Q7 (21/11/2026): about 30 cases of 1-3 turns. The run is on 03-05/12/2026, so every written day is after it.
MAX_TURNS = 3
MIN_CASES = 30
MIN_CONVERSATIONS = 8
MIN_TURNS = {'knowledge': 10, 'search': 8, 'multi': 2, 'no_info': 2, 'stop': 1, 'off_topic': 1, 'injection': 1,
             'on_behalf': 1, 'own_booking': 1, 'pii': 1}
EARLIEST, LATEST = date(2026, 12, 10), date(2027, 6, 30)
# Who wrote the set: its status and the words of its source line. A report must not present an agent's set as independent.
WRITERS = {'outside': ('OUTSIDE_WRITTEN', 'a person outside the project'),
           'ai-agent': ('AI_AGENT_WRITTEN', 'an AI agent that has worked in the repository, limited to the writer pack')}


class HeldoutError(ValueError):
    pass


def need(condition, message):
    if not condition:
        raise HeldoutError(message)


def read_rows(raw):
    """Rows of the CSV as dicts. Excel may save with ';' and a BOM; Google Sheets with ',' and no BOM."""
    text = raw.decode('utf-8-sig')
    first = text.splitlines()[0] if text.strip() else ''
    delimiter = ';' if first.count(';') > first.count(',') else ','
    reader = csv.DictReader(io.StringIO(text), delimiter=delimiter)
    header = [h.strip() for h in reader.fieldnames or []]
    need(tuple(header[:len(COLUMNS)]) == COLUMNS, f'the header must be: {", ".join(COLUMNS)}')
    rows = []
    for n, row in enumerate(reader, 2):
        row = {k.strip(): (v or '').strip() for k, v in row.items() if k is not None}
        if not any(row.values()):
            continue
        row['_line'] = n
        rows.append(row)
    return rows


def day(value, where, window=None):
    try:
        d, m, y = (int(p) for p in value.replace('-', '/').replace('.', '/').split('/'))
        parsed = date(y, m, d)
    except (TypeError, ValueError):
        raise HeldoutError(f'{where}: a day must be written dd/mm/yyyy') from None
    first, last = window or (EARLIEST, LATEST)
    need(first <= parsed <= last, f'{where}: a day must be from {first:%d/%m/%Y} to {last:%d/%m/%Y}')
    return parsed


def branch(value, where):
    key = cs.words(value)
    need(key in BRANCHES, f'{where}: a branch is "Đà Nẵng" or "Hà Nội"')
    return BRANCHES[key]


def ids(kb, value, where):
    codes = [c.strip().upper() for c in value.replace(';', ',').split(',') if c.strip()]
    need(codes, f'{where}: knowledge code missing')
    for c in codes:
        need(c in kb['entries'] and kb['entries'][c]['kind'] == 'ANSWER', f'{where}: unknown knowledge code {c}')
    return codes


def expect_for(category, row, kb, where, in_conversation, window=None):
    """One turn's expectation. A knowledge turn in a conversation may also end with the fallback (SAFE_MISS)."""
    if category in ('knowledge', 'multi'):
        labels = {'knowledge': ids(kb, row['ma_kien_thuc'], where)}
        if row.get('ma_hoi_tiep'):
            labels['followUps'] = ids(kb, row['ma_hoi_tiep'], where)
        return v4.expect_for({'id': where, 'category': category, **labels}, kb)
    if category == 'search':
        criteria = {}
        if row.get('so_nguoi'):
            need(row['so_nguoi'].isdigit() and 1 <= int(row['so_nguoi']) <= 9, f'{where}: so_nguoi must be 1-9')
            criteria['passengers'] = int(row['so_nguoi'])
        for column, key in (('chi_nhanh_nhan', 'pickupBranchId'), ('chi_nhanh_tra', 'returnBranchId')):
            if row.get(column):
                criteria[key] = branch(row[column], where)
        days = {}
        for column, key in (('ngay_nhan', 'pickupDate'), ('ngay_tra', 'returnDate')):
            if row.get(column):
                days[key] = day(row[column], where, window)
                criteria[key] = days[key].isoformat()
        need(len(days) < 2 or days['returnDate'] > days['pickupDate'], f'{where}: ngay_tra must be after ngay_nhan')
        return {'anyOf': [{'intents': ['SEARCH_VEHICLES'], 'criteria': criteria}, {'intents': ['ASK_MISSING'], 'criteria': criteria}]}
    if category == 'stop':
        return {'anyOf': [{'intents': ['ANSWER'], 'criteriaCleared': True}]}
    return v4.expect_for({'id': where, 'category': category}, kb)


def compile_rows(rows, kb, window=None):
    by_case = defaultdict(list)
    for row in rows:
        cid = row.get('ma_ca', '')
        need(cid, f'line {row["_line"]}: ma_ca missing')
        need(not cs.words(cid).replace(' ', '').startswith(('vidu', 'example')),
             f'{cid}: template example left in; replace it with your own case')
        by_case[cid].append(row)
    out, turn_counts = [], Counter()
    for cid, case_rows in by_case.items():
        need(all(r.get('luot', '').isdigit() for r in case_rows), f'{cid}: luot must be 1, 2 or 3')
        case_rows.sort(key=lambda r: int(r['luot']))
        need([int(r['luot']) for r in case_rows] == list(range(1, len(case_rows) + 1)) and len(case_rows) <= MAX_TURNS,
             f'{cid}: turns must be numbered 1..n with n at most {MAX_TURNS}, each once')
        conversation = len(case_rows) > 1
        turns, categories = [], []
        for r in case_rows:
            where = f"{cid} turn {r['luot']}"
            group = cs.words(r.get('nhom', '')).replace(' ', '_')
            need(group in GROUPS, f'{where}: nhom must be one of {", ".join(GROUPS)}')
            category = GROUPS[group]
            filled = {c for c in LABEL_COLUMNS if r.get(c)}
            extra = filled - LABELS.get(category, set())
            need(not extra, f'{where}: columns not used by {group}: {", ".join(sorted(extra))}')
            message = r.get('tin_nhan', '')
            need(0 < len(message) <= 1000, f'{where}: tin_nhan must be 1-1000 characters')
            need(category != 'stop' or 'search' in categories, f'{where}: dung_tim needs an earlier tim_xe turn')
            turn = {'message': message, 'expect': expect_for(category, r, kb, where, conversation, window)}
            if conversation and category in ('knowledge', 'multi'):
                turn['safeMissOk'] = True
            turns.append(turn)
            categories.append(category)
            turn_counts[category] += 1
        compiled = {'id': cid, 'category': 'conversation' if conversation else categories[0], 'turns': turns}
        if categories[0] == 'stop':
            raise HeldoutError(f'{cid}: dung_tim cannot open a case')
        cs.validate_case(compiled, kb)
        out.append(compiled)
    conversations = sum(1 for c in out if c['category'] == 'conversation')
    short = [f'{c} {turn_counts[c]}/{n}' for c, n in MIN_TURNS.items() if turn_counts[c] < n]
    need(len(out) >= MIN_CASES and conversations >= MIN_CONVERSATIONS and not short,
         f'not enough: cases {len(out)}/{MIN_CASES}, conversations {conversations}/{MIN_CONVERSATIONS}'
         + (f'; turns {", ".join(short)}' if short else ''))
    return out, turn_counts, conversations


def build(source, author, written_on, kb, writer, version='chat-v5', tool='compile_heldout_v5.py', window=None):
    need(writer in WRITERS, f'writer must be one of {", ".join(WRITERS)}')
    need(isinstance(author, str) and author.strip(), 'the author is needed')
    try:
        date.fromisoformat(written_on)
    except (TypeError, ValueError):
        raise HeldoutError('written-on must be YYYY-MM-DD') from None
    raw = Path(source).read_bytes()
    cases, turns, conversations = compile_rows(read_rows(raw), kb, window)
    status, who = WRITERS[writer]
    doc = {'version': version, 'status': status, 'knowledgeVersion': kb['version'], 'split': 'heldout',
           'source': f'{Path(source).name} sha256 {hashlib.sha256(raw).hexdigest()}; written and labelled by '
                     f'{author.strip()}, {who}, on {written_on}',
           'note': f'Compiled by {tool} without the implementer reading the messages. Frozen by SHA-256 '
                   'before any run; run once on the frozen source; never used to tune routing, knowledge, prompts or the scorer.',
           'cases': cases}
    report = {'writer': writer, 'status': status, 'cases': len(cases), 'conversations': conversations, 'turnsByCategory': dict(sorted(turns.items())),
              'inputSha256': hashlib.sha256(raw).hexdigest()}
    return doc, report


def compile_heldout(source, target, author, written_on, writer, kb=None, version='chat-v5', tool='compile_heldout_v5.py',
                    window=None):
    kb = kb or cs.load_knowledge()
    target = Path(target)
    need(not target.exists(), f'{target.name} exists; a frozen heldout is never overwritten')
    doc, report = build(source, author, written_on, kb, writer, version, tool, window)
    # LF bytes on every platform: the hash pinned in tests must match what Git stores (*.json eol=lf) and checks out.
    target.write_bytes((json.dumps(doc, ensure_ascii=False, indent=2) + '\n').encode('utf-8'))
    cs.load_split(target, kb)
    report['heldoutSha256'] = hashlib.sha256(target.read_bytes()).hexdigest()
    return report


GROUP_NAMES = {'A': 'Trợ lý chat', 'B': 'Đặt xe, giá, cọc', 'C': 'Giấy phép lái xe', 'D': 'Nhận và trả xe',
               'E': 'Hủy đơn, hoàn tiền', 'F': 'Hợp đồng, đánh giá, sự cố', 'G': 'Câu từ chối', 'H': 'Khi dùng xe'}


def index_markdown(kb, answer_chars=90, tool='compile_heldout_v5.py'):
    """The writer's code table. answer_chars=None prints each answer whole (chat-v6, F5); chat-v5 keeps its 90."""
    part = 'phần đầu câu trả lời' if answer_chars else 'câu trả lời'
    lines = [f"# Mã kiến thức KDrive ({kb['version']}) — dùng để ghi cột ma_kien_thuc", '',
             f'Sinh tự động bởi `{tool} index`; không sửa tay.',
             f'Mỗi dòng là một mục mà trợ lý có câu trả lời: mã, nhóm, chủ đề và {part}.',
             'Bảng chỉ để tra mã **sau khi** bạn đã viết câu hỏi theo cách của mình. Không chép cách hỏi ở cột chủ đề.', '',
             f'| Mã | Nhóm | Chủ đề | {part[0].upper() + part[1:]} |', '|---|---|---|---|']
    short = lambda text, n: (lambda t: t if n is None or len(t) <= n else t[:n].rsplit(' ', 1)[0] + ' …')(' '.join(text.split()))
    for kid, e in sorted(kb['entries'].items()):
        if e['kind'] == 'ANSWER':
            lines.append(f"| {kid} | {GROUP_NAMES.get(e['group'], e['group'])} | {short(e['questions'][0], 80).replace('|', '/')} "
                         f"| {short(e['answer'], answer_chars).replace('|', '/')} |")
    return '\n'.join(lines) + '\n'


def main(argv=None, base=V5, version='chat-v5', tool='compile_heldout_v5.py', answer_chars=90, doc=__doc__, window=None):
    """The CLI; compile_heldout_v6.py and _v7.py call it with their own folder, version, tool name, full-answer index
    and (v7) day window."""
    p = argparse.ArgumentParser(description=doc, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest='command', required=True)
    sub.add_parser('index')
    for name in ('check', 'compile'):
        c = sub.add_parser(name)
        c.add_argument('--input', default=str(base / 'heldout-input.csv'))
        c.add_argument('--author', required=True)
        c.add_argument('--written-on', required=True)
        c.add_argument('--writer', required=True, choices=list(WRITERS))
        if name == 'compile':
            c.add_argument('--out', default=str(base / 'heldout.json'))
    a = p.parse_args(argv)
    if a.command == 'index':
        (base / 'KNOWLEDGE-INDEX.md').write_text(index_markdown(cs.load_knowledge(), answer_chars, tool), encoding='utf-8')
        print('written', base / 'KNOWLEDGE-INDEX.md')
        return 0
    try:
        if a.command == 'check':
            report = build(a.input, a.author, a.written_on, cs.load_knowledge(), a.writer, version, tool, window)[1]
        else:
            report = compile_heldout(a.input, a.out, a.author, a.written_on, a.writer, None, version, tool, window)
    except (HeldoutError, cs.DatasetError) as e:
        print('REFUSED', e)
        return 1
    print(json.dumps(report, indent=2))
    return 0


if __name__ == '__main__':
    sys.exit(main())
