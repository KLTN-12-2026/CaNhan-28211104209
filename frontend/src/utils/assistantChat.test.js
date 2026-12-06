import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CHAT_CUT_NOTICE, CHAT_MAX_ASSISTANT_TURN, CHAT_MAX_MESSAGE, chatHistory, chatRequestBody, limitChatInput, nextCriteria, validChatFollowUps, validChatOptions } from './assistantChat.js';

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

const option = (id, title = 'Có phải đặt cọc không?') => ({ id, title });

test('L2: CLARIFY needs one to three suggested entries', () => {
  assert.equal(validChatOptions('CLARIFY', [option('K-C01'), option('K-B07'), option('K-E02')]), true);
  assert.equal(validChatOptions('CLARIFY', []), false);
  assert.equal(validChatOptions('CLARIFY', [option('K-C01'), option('K-B07'), option('K-E02'), option('K-E01')]), false);
  assert.equal(validChatOptions('CLARIFY', undefined), false);
});

test('L2: suggestions only on CLARIFY or an ANSWER, each a knowledge ID with a title, no duplicates', () => {
  assert.equal(validChatOptions('ANSWER', [option('K-D03')]), true);
  assert.equal(validChatOptions('ANSWER', []), true);
  for (const intent of ['OUT_OF_SCOPE', 'SEARCH_VEHICLES', 'ASK_MISSING']) {
    assert.equal(validChatOptions(intent, []), true, intent);
    assert.equal(validChatOptions(intent, [option('K-D03')]), false, intent);
  }
  for (const bad of [[option('X-01')], [option('K-Z01')], [{ id: 'K-D03', title: ' ' }], [{ id: 'K-D03' }], [null],
    [option('K-D03'), option('K-D03')], [option('K-D03', 'x'.repeat(501))]])
    assert.equal(validChatOptions('ANSWER', bad), false, JSON.stringify(bad).slice(0, 60));
});

test('L2: a clicked suggestion sends its ID; a typed question does not', () => {
  assert.deepEqual(chatRequestBody({ message: 'Hủy đơn?' }), { message: 'Hủy đơn?' });
  assert.deepEqual(chatRequestBody({ message: 'Hủy đơn có được hoàn tiền không?', choice: 'K-E02', history: [{ role: 'user', text: 'Hủy đơn?' }] }),
    { message: 'Hủy đơn có được hoàn tiền không?', messages: [{ role: 'user', text: 'Hủy đơn?' }], choice: 'K-E02' });
  assert.deepEqual(chatRequestBody({ message: '4 người', criteria: { passengers: null } }), { message: '4 người', criteria: { passengers: null } });
});

test('L4: follow-ups are up to three distinct entries that the reply does not already cite or suggest', () => {
  const o = id => ({ id, title: 'Câu ' + id });
  assert.equal(validChatFollowUps([]), true);
  assert.equal(validChatFollowUps([o('K-B07'), o('K-H07'), o('K-H05')], [o('K-C01')]), true);
  assert.equal(validChatFollowUps([o('K-H05')], [], [o('K-E01'), o('K-E02')]), true);
  assert.equal(validChatFollowUps(undefined), false);
  assert.equal(validChatFollowUps([o('K-B07'), o('K-H07'), o('K-H05'), o('K-H03')]), false);
  assert.equal(validChatFollowUps([o('K-B07'), o('K-B07')]), false);
  assert.equal(validChatFollowUps([o('K-C01')], [o('K-C01')]), false);
  assert.equal(validChatFollowUps([o('K-E01')], [], [o('K-E01')]), false);
  for (const bad of [[{ id: 'B07', title: 'x' }], [{ id: 'K-B07', title: ' ' }], [{ id: 'K-B07' }], [null], [{ id: 'K-B07', title: 'x'.repeat(501) }]])
    assert.equal(validChatFollowUps(bad), false, JSON.stringify(bad).slice(0, 60));
});

test('K4 (Q5): a reply without criteria keeps the search, empty criteria end it, new criteria replace it', () => {
  const current = { pickupDate: '2026-11-29', returnDate: null, passengers: 3, askedField: 'returnDate' };
  assert.equal(nextCriteria(current, undefined), current);
  assert.equal(nextCriteria(current, null), current);
  const stopped = { pickupDate: null, returnDate: null, pickupBranchId: null, returnBranchId: null, passengers: null,
    budgetVndTotal: null, transmission: null, askedField: null };
  assert.equal(nextCriteria(current, stopped), null);
  assert.equal(nextCriteria(null, stopped), null);
  const kept = { ...current, returnDate: '2026-12-02', askedField: 'pickupBranchId' };
  assert.deepEqual(nextCriteria(current, kept), kept);
  // Negative: one known field is still a search, even with nothing being asked.
  const oneField = { ...stopped, passengers: 4 };
  assert.deepEqual(nextCriteria(null, oneField), oneField);
  // The stop signal is never sent back: no criteria in the next request.
  assert.equal(chatRequestBody({ message: 'Xin chào', criteria: nextCriteria(current, stopped) }).criteria, undefined);
});
