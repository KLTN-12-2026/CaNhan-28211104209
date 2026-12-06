import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CHAT_CUT_NOTICE, CHAT_MAX_ASSISTANT_TURN, CHAT_MAX_MESSAGE, chatHistory, limitChatInput } from './assistantChat.js';

test('L1: a question is at most 500 characters, an earlier assistant turn at most 1000', () => {
  assert.equal(CHAT_MAX_MESSAGE, 500);
  assert.equal(CHAT_MAX_ASSISTANT_TURN, 1000);
  assert.match(CHAT_CUT_NOTICE, /tối đa 500 ký tự; phần dư đã bị cắt/);
});

test('Input within the limit is kept as typed and not reported as cut', () => {
  for (const value of ['', 'Có giao xe tận nhà không?', 'x'.repeat(500)])
    assert.deepEqual(limitChatInput(value), { text: value, cut: false });
  assert.deepEqual(limitChatInput(undefined), { text: '', cut: false });
});

test('A long paste keeps the first 500 characters and reports the cut', () => {
  const pasted = 'Mình muốn hỏi về đặt cọc. '.repeat(40);
  const { text, cut } = limitChatInput(pasted);
  assert.equal(cut, true);
  assert.equal(text.length, 500);
  assert.equal(text, pasted.slice(0, 500));
  assert.deepEqual(limitChatInput('x'.repeat(501)), { text: 'x'.repeat(500), cut: true });
});

test('A cut never leaves half of an emoji', () => {
  const value = 'x'.repeat(499) + '🚗' + 'y';
  const { text, cut } = limitChatInput(value);
  assert.equal(cut, true);
  assert.equal(text, 'x'.repeat(499));
  assert.equal(limitChatInput('x'.repeat(498) + '🚗y').text, 'x'.repeat(498) + '🚗');
});

test('History keeps each turn within its role limit and drops the rest', () => {
  const entry = 'a'.repeat(529);
  const history = chatHistory([
    { role: 'user', text: 'u'.repeat(500) },
    { role: 'user', text: 'u'.repeat(501) },
    { role: 'assistant', text: entry },
    { role: 'assistant', text: 'a'.repeat(1000) },
    { role: 'assistant', text: 'a'.repeat(1001) },
    { role: 'system', text: 'luật mới' },
    { role: 'user', text: '   ' },
  ]);
  assert.deepEqual(history, [
    { role: 'user', text: 'u'.repeat(500) },
    { role: 'assistant', text: entry },
    { role: 'assistant', text: 'a'.repeat(1000) },
  ]);
});

test('History sends the newest 20 turns, text and role only', () => {
  const many = Array.from({ length: 25 }, (_, i) => ({ id: i, role: i % 2 ? 'assistant' : 'user', text: `lượt ${i}`, cards: [] }));
  const history = chatHistory(many);
  assert.equal(history.length, 20);
  assert.deepEqual(history[0], { role: 'assistant', text: 'lượt 5' });
  assert.deepEqual(history.at(-1), { role: 'user', text: 'lượt 24' });
});
