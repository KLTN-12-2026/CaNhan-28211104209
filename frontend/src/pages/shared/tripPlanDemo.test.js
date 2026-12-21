import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import process from 'node:process';
import { act, createElement as h } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';

// NV4 in the preview (demo) build: the planner left the menu there too, so the demo booking page must open it with the
// trip's day, and the demo planner must start on that day.
let dom, vite, root, container, createRoot, Router, Routes, Route, Auth, Demo, Detail, Planner;
const globals = new Map();
const oldMode = process.env.VITE_DATA_MODE;

before(async () => {
  dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document, navigator: dom.window.navigator, HTMLElement: dom.window.HTMLElement, localStorage: dom.window.localStorage, sessionStorage: dom.window.sessionStorage, Node: dom.window.Node, Event: dom.window.Event, MutationObserver: dom.window.MutationObserver, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  process.env.VITE_DATA_MODE = 'demo';
  ({ createRoot } = await import('react-dom/client'));
  ({ MemoryRouter: Router, Routes, Route } = await import('react-router-dom'));
  const dir = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root: dir, configFile: `${dir}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  assert.equal((await vite.ssrLoadModule('/src/demo/config.js')).DEMO_MODE, true, 'the suite runs in the demo build');
  ({ BookingDetailScreen: Detail } = await vite.ssrLoadModule('/src/pages/shared/BookingScreens.jsx'));
  ({ ItineraryScreen: Planner } = await vite.ssrLoadModule('/src/pages/shared/AiScreens.jsx'));
  ({ DemoProvider: Demo } = await vite.ssrLoadModule('/src/context/DemoContext.jsx'));
  ({ default: Auth } = await vite.ssrLoadModule('/src/context/AuthContext.jsx'));
});
after(async () => {
  if (root) await act(async () => root.unmount()); await vite?.close();
  if (oldMode === undefined) delete process.env.VITE_DATA_MODE; else process.env.VITE_DATA_MODE = oldMode;
  for (const [key, value] of globals) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; }
  dom?.window.close();
});

async function mount(path, element, entry) {
  if (root) await act(async () => root.unmount());
  sessionStorage.clear();
  document.body.replaceChildren(); container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  const user = { id: 'u1', role: 'USER', fullName: 'Minh Anh · Demo' };
  await act(async () => root.render(h(Router, { initialEntries: [entry] }, h(Auth.Provider, { value: { user, isAuthenticated: true } },
    h(Demo, null, h(Routes, null, h(Route, { path, element })))))));
}

test('a demo booking ahead offers the suggestion with its pickup day', async () => {
  await mount('/user/bookings/:bookingId', h(Detail, { area: 'user' }), '/user/bookings/KD-1001');
  const a = container.querySelector('[aria-label="Gợi ý lộ trình cho chuyến thuê"] a');
  assert.ok(a, container.textContent.slice(0, 300));
  const pickup = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + 3 * 86400000));
  assert.equal(a.getAttribute('href'), `/ai/itinerary?tab=plan&date=${pickup}`, 'the demo has no branch ids: day only');
});

test('a completed demo booking offers none', async () => {
  await mount('/user/bookings/:bookingId', h(Detail, { area: 'user' }), '/user/bookings/KD-1004');
  assert.ok(container.textContent.includes('KD-1004'));
  assert.equal(container.querySelector('[aria-label="Gợi ý lộ trình cho chuyến thuê"]'), null);
});

test('the demo planner starts on the linked day and ignores a day that does not exist', async () => {
  await mount('/ai/itinerary', h(Planner), '/ai/itinerary?tab=plan&date=2027-01-15');
  assert.ok(container.textContent.includes('Gợi ý lộ trình cho chuyến thuê'));
  assert.equal(container.querySelector('input[type="date"]').value, '2027-01-15');
  await mount('/ai/itinerary', h(Planner), '/ai/itinerary?tab=plan&date=2027-02-30');
  assert.notEqual(container.querySelector('input[type="date"]').value, '2027-02-30');
  await mount('/ai/itinerary', h(Planner), '/ai/itinerary?tab=plan&date=2027-13-45');
  assert.match(container.querySelector('input[type="date"]').value, /^\d{4}-\d{2}-\d{2}$/);
});
