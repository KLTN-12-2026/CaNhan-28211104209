"""Compile the chat-v8 writer pack using the shared v5 format and validation.

Only synthetic inputs are used to test this pack. Run the frozen set before 04/01/2027;
labelled days must lie in 04/01/2027 through 30/06/2027, inclusive.

  python compile_heldout_v8.py index
  python compile_heldout_v8.py check --writer KIND --author NAME --written-on YYYY-MM-DD
  python compile_heldout_v8.py compile --writer KIND --author NAME --written-on YYYY-MM-DD

KIND is outside or ai-agent: record the actual writer. Reports contain counts and hashes,
never messages. Existing outputs are never overwritten. Use --branch-names website
with run_chat_live.py (chat-v8/README.md).
"""
import sys
from datetime import date
from pathlib import Path

import compile_heldout_v5 as v5

V8 = Path(__file__).resolve().parent / 'chat-v8'
VERSION = 'chat-v8'
TOOL = 'compile_heldout_v8.py'
ANSWER_CHARS = None  # whole answers in the code table, as chat-v6
WINDOW = (date(2027, 1, 4), date(2027, 6, 30))


def compile_heldout(source, target, author, written_on, writer, kb=None):
    return v5.compile_heldout(source, target, author, written_on, writer, kb, VERSION, TOOL, WINDOW)


def build(source, author, written_on, kb, writer):
    return v5.build(source, author, written_on, kb, writer, VERSION, TOOL, WINDOW)


def index_markdown(kb):
    return v5.index_markdown(kb, ANSWER_CHARS, TOOL)


def main(argv=None):
    return v5.main(argv, V8, VERSION, TOOL, ANSWER_CHARS, __doc__, WINDOW)


if __name__ == '__main__':
    sys.exit(main())
