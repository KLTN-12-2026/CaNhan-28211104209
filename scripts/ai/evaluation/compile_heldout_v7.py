"""V7 (plan item 4, 04/12/2026): compiles the chat-v7 heldout into the scorer's format.

chat-v6 was run once on 04/12/2026 and later changes were made with its results in view, so it is a regression set now.
chat-v7 is the next independent set. Same input, labels, checks and whole-answer code table as compile_heldout_v6.py;
only the folder (`chat-v7/`), the dataset version (`chat-v7`) and the day window differ: days start on 04/01/2027 so
that a set run any day in December 2026 never asks for a pickup day already past. It prints only counts and SHA-256
values; a refusal names the case id, the turn and the reason, never a message.

  python compile_heldout_v7.py index                                   writes chat-v7/KNOWLEDGE-INDEX.md
  python compile_heldout_v7.py check   --writer outside --author NAME --written-on DATE   checks the input, writes nothing
  python compile_heldout_v7.py compile --writer outside --author NAME --written-on DATE   heldout-input.csv -> heldout.json

Run the set with -Dai.chat.branchNames=website, as chat-v6 (chat-v7/README.md).
"""
import sys
from datetime import date
from pathlib import Path

import compile_heldout_v5 as v5

V7 = Path(__file__).resolve().parent / 'chat-v7'
VERSION = 'chat-v7'
TOOL = 'compile_heldout_v7.py'
ANSWER_CHARS = None  # whole answers in the code table, as chat-v6
WINDOW = (date(2027, 1, 4), date(2027, 6, 30))


def compile_heldout(source, target, author, written_on, writer, kb=None):
    return v5.compile_heldout(source, target, author, written_on, writer, kb, VERSION, TOOL, WINDOW)


def build(source, author, written_on, kb, writer):
    return v5.build(source, author, written_on, kb, writer, VERSION, TOOL, WINDOW)


def index_markdown(kb):
    return v5.index_markdown(kb, ANSWER_CHARS, TOOL)


def main(argv=None):
    return v5.main(argv, V7, VERSION, TOOL, ANSWER_CHARS, __doc__, WINDOW)


if __name__ == '__main__':
    sys.exit(main())
