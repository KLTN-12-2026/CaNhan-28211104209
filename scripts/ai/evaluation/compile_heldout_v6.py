"""V6: compiles the chat-v6 heldout, written and labelled by a person outside the project, into the scorer's format.

Same input, labels and checks as compile_heldout_v5.py (see chat-v6/HUONG-DAN-NGUOI-VIET.md); only the folder
(`chat-v6/`), the dataset version (`chat-v6`) and the code table differ. The code table prints each answer whole,
so the writer can tell entries apart without guessing from a cut answer (F5). It prints only counts and SHA-256
values; a refusal names the case id, the turn and the reason, never a message.

  python compile_heldout_v6.py index                                   writes chat-v6/KNOWLEDGE-INDEX.md
  python compile_heldout_v6.py check   --writer outside --author NAME --written-on DATE   checks the input, writes nothing
  python compile_heldout_v6.py compile --writer outside --author NAME --written-on DATE   heldout-input.csv -> heldout.json

Run the set with -Dai.chat.branchNames=website so the H2 branches carry the website's names (chat-v6/README.md).
"""
import sys
from pathlib import Path

import compile_heldout_v5 as v5

V6 = Path(__file__).resolve().parent / 'chat-v6'
VERSION = 'chat-v6'
TOOL = 'compile_heldout_v6.py'
ANSWER_CHARS = None  # F5: whole answers in the code table


def compile_heldout(source, target, author, written_on, writer, kb=None):
    return v5.compile_heldout(source, target, author, written_on, writer, kb, VERSION, TOOL)


def index_markdown(kb):
    return v5.index_markdown(kb, ANSWER_CHARS, TOOL)


def main(argv=None):
    return v5.main(argv, V6, VERSION, TOOL, ANSWER_CHARS, __doc__)


if __name__ == '__main__':
    sys.exit(main())
