import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

// C-ITIN-CHAT2: a sightseeing answer carries what the chat read; its button opens "Lập hành trình" filled in, and the
// page keeps only well-formed values.
let server, ChatItineraryLink, MemoryRouter, validItineraryLink, planTabLink, planTabQuery, validChatResponse;
before(async () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ ChatItineraryLink } = await server.ssrLoadModule('/src/components/ai/AssistantChat.jsx'));
  ({ MemoryRouter } = await server.ssrLoadModule('react-router-dom'));
  ({ validItineraryLink, planTabLink } = await server.ssrLoadModule('/src/utils/assistantChat.js'));
  ({ planTabQuery } = await server.ssrLoadModule('/src/pages/api/ApiItineraryPlannerPage.jsx'));
  ({ validChatResponse } = await server.ssrLoadModule('/src/api/assistantChat.js'));
});
after(async () => { await server?.close(); });

const link = (extra = {}) => ({ startBranchId: 'dn', tripDate: '2026-12-17', startTime: '08:00', endTime: '17:00', startLocationId: 'loc-1', ...extra });
const empty = { startBranchId: null, tripDate: null, startTime: null, endTime: null, startLocationId: null };
const answer = (extra = {}) => ({
  intent: 'ANSWER', reply: 'Mình gợi ý một ngày đi các điểm trong danh mục KDrive quanh KDrive Đà Nẵng.', citations: [],
  knowledgeVersion: 'v', criteria: null, missing: [], cards: [], options: [], followUps: [],
  quota: { limit: 6, used: 0, remaining: 6, resetAt: '2026-12-13T00:00:00Z', hotline: { number: '10008888', sample: true } },
  itinerary: link(), ...extra,
});

test('the prefill is optional, well formed, a forward window, and a start place only with a branch and a day', () => {
  assert.equal(validItineraryLink(undefined, 'ANSWER'), true);
  assert.equal(validItineraryLink(null, 'SEARCH_VEHICLES'), true);
  assert.equal(validItineraryLink(link(), 'ANSWER'), true);
  assert.equal(validItineraryLink(empty, 'ANSWER'), true, 'an ask-back opens the page empty');
  assert.equal(validItineraryLink(link({ startLocationId: null }), 'ANSWER'), true);
  assert.equal(validItineraryLink(link(), 'SEARCH_VEHICLES'), false, 'only on an ANSWER');
  assert.equal(validItineraryLink([], 'ANSWER'), false);
  assert.equal(validItineraryLink(link({ tripDate: '17/12/2026' }), 'ANSWER'), false);
  assert.equal(validItineraryLink(link({ tripDate: '2027-02-30' }), 'ANSWER'), false, 'not a calendar day');
  assert.equal(validItineraryLink(link({ startTime: '8:00' }), 'ANSWER'), false);
  assert.equal(validItineraryLink(link({ startTime: '17:00', endTime: '08:00' }), 'ANSWER'), false, 'backward window');
  assert.equal(validItineraryLink(link({ endTime: null }), 'ANSWER'), false, 'both hours or neither');
  assert.equal(validItineraryLink(link({ startBranchId: '<script>' }), 'ANSWER'), false);
  assert.equal(validItineraryLink({ ...empty, startLocationId: 'loc-1' }, 'ANSWER'), false, 'a start place needs a branch and a day');
});

test('a chat response may carry the prefill on an answer, never beside vehicle cards', () => {
  assert.equal(validChatResponse(answer()), true);
  assert.equal(validChatResponse(answer({ itinerary: undefined })), true);
  assert.equal(validChatResponse(answer({ itinerary: link({ tripDate: 'x' }) })), false);
  const card = { vehicleId: 'v1' };
  assert.equal(validChatResponse(answer({ cards: [card] })), false);
});

test('the button opens the plan tab with what was read, and the page keeps only well-formed values', () => {
  const href = planTabLink(link());
  assert.equal(href, '/ai/itinerary?tab=plan&date=2026-12-17&start=08%3A00&end=17%3A00&startBranchId=dn&startLocationId=loc-1');
  assert.equal(planTabLink(empty), '/ai/itinerary?tab=plan');
  const html = renderToStaticMarkup(React.createElement(MemoryRouter, null, React.createElement(ChatItineraryLink, { itinerary: link() })));
  assert.match(html, /Mở Gợi ý lộ trình để chỉnh và xem trước/);
  assert.match(html, /href="\/ai\/itinerary\?tab=plan&amp;date=2026-12-17/);
  const read = (q) => planTabQuery(new URLSearchParams(q), '2026-12-14', '2027-03-14');
  assert.deepEqual(read(href.split('?')[1]),
    { tripDate: '2026-12-17', startTime: '08:00', endTime: '17:00', startBranchId: 'dn', startLocationId: 'loc-1' });
  assert.equal(read('date=2026-12-17'), null, 'no tab, no prefill');
  assert.equal(read('tab=plan&date=2026-12-13').tripDate, '', 'a past day is dropped');
  assert.equal(read('tab=plan&date=2027-03-15').tripDate, '', 'beyond 90 days is dropped');
  assert.equal(read('tab=plan&date=2027-02-30').tripDate, '', 'a day that does not exist is dropped');
  assert.equal(read('tab=plan&date=2027-02-28').tripDate, '2027-02-28');
  assert.deepEqual([read('tab=plan&start=17:00&end=08:00').startTime, read('tab=plan&start=17:00&end=08:00').endTime], ['', ''], 'backward window dropped');
  assert.equal(read('tab=plan&start=08:00').startTime, '', 'one hour alone is dropped');
  assert.equal(read('tab=plan&startBranchId=%3Cscript%3E&startLocationId=a%20b').startBranchId, '');
  assert.equal(read('tab=plan&startLocationId=a%20b').startLocationId, '');
});
