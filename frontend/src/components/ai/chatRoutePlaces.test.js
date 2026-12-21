import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

// P7b: the chat's places along a route, its link to the trip route tab, and how the itinerary page reads that link.
let server, ChatRoutePlaces, MemoryRouter, validRoutePlaces, routeTabLink, routeTabQuery, validChatResponse;
before(async () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ ChatRoutePlaces } = await server.ssrLoadModule('/src/components/ai/AssistantChat.jsx'));
  ({ MemoryRouter } = await server.ssrLoadModule('react-router-dom'));
  ({ validRoutePlaces, routeTabLink } = await server.ssrLoadModule('/src/utils/assistantChat.js'));
  ({ routeTabQuery } = await server.ssrLoadModule('/src/pages/api/ApiItineraryPlannerPage.jsx'));
  ({ validChatResponse } = await server.ssrLoadModule('/src/api/assistantChat.js'));
});
after(async () => { await server?.close(); });

const route = () => ({
  status: 'VERIFIED', pickupBranchId: 'dn', pickupName: 'KDrive Đà Nẵng', returnBranchId: 'hue', returnName: 'KDrive Huế', corridorKm: 5,
  places: [{ locationId: 'p1', name: 'Hải Vân Quan', categoryName: 'Di tích', detourKm: 2.3 }, { locationId: 'p2', name: 'Đầm Lập An', categoryName: null, detourKm: 0 }],
  attribution: '© OpenStreetMap contributors; OSRM driving estimate',
});
const answer = (extra = {}) => ({
  intent: 'ANSWER', reply: 'Các điểm trong danh mục KDrive gần tuyến…', citations: [{ id: 'K-D07', title: 'Có điểm tham quan nào dọc tuyến đường?' }],
  knowledgeVersion: 'v', criteria: null, missing: [], cards: [], options: [], followUps: [],
  quota: { limit: 6, used: 0, remaining: 6, resetAt: '2026-12-13T00:00:00Z', hotline: { number: '10008888', sample: true } },
  routePlaces: route(), ...extra,
});

test('route places are two different branches, at most five distinct places, places only on a verified route', () => {
  assert.equal(validRoutePlaces(null, 'ANSWER'), true);
  assert.equal(validRoutePlaces(undefined, 'SEARCH_VEHICLES'), true);
  assert.equal(validRoutePlaces(route(), 'ANSWER'), true);
  assert.equal(validRoutePlaces({ ...route(), status: 'NO_ROUTE', places: [] }, 'ANSWER'), true);
  assert.equal(validRoutePlaces(route(), 'SEARCH_VEHICLES'), false, 'only on an ANSWER');
  assert.equal(validRoutePlaces({ ...route(), status: 'UNAVAILABLE' }, 'ANSWER'), false, 'no places without a verified route');
  assert.equal(validRoutePlaces({ ...route(), status: 'MAYBE' }, 'ANSWER'), false);
  assert.equal(validRoutePlaces({ ...route(), returnBranchId: 'dn' }, 'ANSWER'), false, 'two different branches');
  const six = Array.from({ length: 6 }, (_, i) => ({ locationId: `p${i}`, name: `Điểm ${i}`, categoryName: null, detourKm: 1 }));
  assert.equal(validRoutePlaces({ ...route(), places: six }, 'ANSWER'), false, 'at most five');
  assert.equal(validRoutePlaces({ ...route(), places: [route().places[0], route().places[0]] }, 'ANSWER'), false, 'distinct');
  assert.equal(validRoutePlaces({ ...route(), places: [{ ...route().places[0], detourKm: -1 }] }, 'ANSWER'), false);
  assert.equal(validRoutePlaces({ ...route(), places: [{ ...route().places[0], name: ' ' }] }, 'ANSWER'), false);
});

test('a chat response may carry route places on an answer, never with vehicle cards', () => {
  assert.equal(validChatResponse(answer()), true);
  assert.equal(validChatResponse(answer({ routePlaces: null })), true);
  assert.equal(validChatResponse(answer({ routePlaces: { ...route(), places: [{ locationId: 'x' }] } })), false);
});

test('the link opens the trip route tab with both branches, and the page reads only well-formed ids', () => {
  const link = routeTabLink(route());
  assert.equal(link, '/ai/itinerary?tab=route&pickupBranchId=dn&returnBranchId=hue');
  assert.deepEqual(routeTabQuery(new URLSearchParams(link.split('?')[1])), { pickupBranchId: 'dn', returnBranchId: 'hue' });
  assert.equal(routeTabQuery(new URLSearchParams('pickupBranchId=dn&returnBranchId=hue')), null, 'no tab, no prefill');
  assert.deepEqual(routeTabQuery(new URLSearchParams('tab=route&pickupBranchId=%3Cscript%3E&returnBranchId=hue')), { pickupBranchId: '', returnBranchId: 'hue' });
});

test('the chat shows a link to the filled-in trip route tab and the map attribution', () => {
  const html = renderToStaticMarkup(React.createElement(MemoryRouter, null, React.createElement(ChatRoutePlaces, { routePlaces: route() })));
  assert.match(html, /href="\/ai\/itinerary\?tab=route&amp;pickupBranchId=dn&amp;returnBranchId=hue"/);
  assert.match(html, /Mở lộ trình chuyến đi/);
  assert.match(html, /Bản đồ: © OpenStreetMap contributors/);
});
