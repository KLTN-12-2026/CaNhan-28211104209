"""HELDOUT-V9: compiles the merged chat-v9 heldout (chat-v9/heldout-input.csv) into the scorer's format.

Same columns, groups, labels and day window as chat-v8 (04/01-30/06/2027); only the folder, version and tool name
differ. The v9 set was written by three AI assistants from the v9 prompt and merged by the implementer, so it is
compiled with --writer ai-agent. Budget and gearbox notes in ghi_chu are not labels and are not scored.

  python -X utf8 compile_heldout_v9.py check   --writer ai-agent --author NAME --written-on YYYY-MM-DD
  python -X utf8 compile_heldout_v9.py compile --writer ai-agent --author NAME --written-on YYYY-MM-DD
"""
import sys
from datetime import date
from pathlib import Path

import compile_heldout_v5 as v5

V9 = Path(__file__).resolve().parent / 'chat-v9'
VERSION = 'chat-v9'
TOOL = 'compile_heldout_v9.py'
ANSWER_CHARS = None
WINDOW = (date(2027, 1, 4), date(2027, 6, 30))


def compile_heldout(source, target, author, written_on, writer, kb=None):
    return v5.compile_heldout(source, target, author, written_on, writer, kb, VERSION, TOOL, WINDOW)


def build(source, author, written_on, kb, writer):
    return v5.build(source, author, written_on, kb, writer, VERSION, TOOL, WINDOW)


def index_markdown(kb):
    return v5.index_markdown(kb, ANSWER_CHARS, TOOL)


def main(argv=None):
    return v5.main(argv, V9, VERSION, TOOL, ANSWER_CHARS, __doc__, WINDOW)


if __name__ == '__main__':
    sys.exit(main())
