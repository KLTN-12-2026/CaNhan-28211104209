import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement as h } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';

// NV4 (21/12/2026): the itinerary planner leaves the main menu; the customer opens it from a booking, with that trip's
// day and pickup branch filled in, under the name "Gợi ý lộ trình cho chuyến thuê".
let dom, vite, root, container, createRoot, Router, Routes, Route, Auth, Detail, Navbar, Footer, client, link;
let handler;
const globals = new Map();
const DAY = 86400000;
const iso = ms => new Date(ms).toISOString();
const booking = (over = {}) => ({ id: 'b1', version: 1, status: 'CONFIRMED', vehicleName: 'Xe fixture', customerName: 'Khách fixture', pickupName: 'KDrive Đà Nẵng',
  returnName: 'KDrive Đà Nẵng', pickupBranchId: 'dn', returnBranchId: 'dn', createdAt: iso(Date.now() - DAY), startAt: iso(Date.now() + 3 * DAY),
  endAt: iso(Date.now() + 5 * DAY), total: 1300000, rentalTotal: 1300000, oneWayFee: 0, deposit: { required: false }, ...over });

before(async () => {
  dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document, navigator: dom.window.navigator, HTMLElement: dom.window.HTMLElement, localStorage: dom.window.localStorage, sessionStorage: dom.window.sessionStorage, Node: dom.window.Node, Event: dom.window.Event, MutationObserver: dom.window.MutationObserver, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  ({ createRoot } = await import('react-dom/client'));
  ({ MemoryRouter: Router, Routes, Route } = await import('react-router-dom'));
  const dir = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root: dir, configFile: `${dir}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ ApiBookingDetailPage: Detail } = await vite.ssrLoadModule('/src/pages/api/ApiScreens.jsx'));
  ({ default: Navbar } = await vite.ssrLoadModule('/src/components/common/Navbar.jsx'));
  ({ default: Footer } = await vite.ssrLoadModule('/src/components/common/Footer.jsx'));
  ({ default: Auth } = await vite.ssrLoadModule('/src/context/AuthContext.jsx'));
  ({ default: client } = await vite.ssrLoadModule('/src/api/client.js'));
  link = await vite.ssrLoadModule('/src/utils/tripPlanLink.js');
  client.defaults.adapter = async config => ({ config, data: await handler(config), status: 200, statusText: 'OK', headers: {} });
});
after(async () => {
  if (root) await act(async () => root.unmount()); await vite?.close();
  for (const [key, value] of globals) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; }
  dom?.window.close();
});

const settle = () => act(async () => { for (let i = 0; i < 5; i++) await new Promise(r => setTimeout(r, 0)); });
async function mount(user, path, element, entry = path) {
  if (root) await act(async () => root.unmount());
  document.body.replaceChildren(); container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  await act(async () => root.render(h(Router, { initialEntries: [entry] },
    h(Auth.Provider, { value: { user, isAuthenticated: Boolean(user), logout() {} } }, h(Routes, null, h(Route, { path, element }))))));
  await settle();
}
async function openRouteTab(b) {
  handler = config => (config.url === '/bookings/b1' ? { booking: b, history: [], records: [] } : config.url.endsWith('/deposit') ? { deposit: b.deposit, payments: [], refunds: [] } : config.url.includes('/review') ? null : []);
  await mount({ id: 'u1', role: 'USER' }, '/user/bookings/:bookingId', h(Detail, { area: 'user' }), '/user/bookings/b1');
  const tab = [...container.querySelectorAll('[role="tab"], button')].find(el => el.textContent.trim() === 'Lộ trình chuyến đi');
  if (tab) { await act(async () => tab.click()); await settle(); }
  return tab;
}

test('the link carries the pickup day in Vietnam time and the pickup branch', () => {
  const now = new Date('2026-12-21T05:00:00Z');
  // 23:30 on 23/12 UTC is already 24/12 in Vietnam.
  const b = { status: 'CONFIRMED', startAt: '2026-12-23T17:30:00Z', endAt: '2026-12-26T03:00:00Z', pickupBranchId: 'dn' };
  assert.equal(link.tripPlanLink(b, now), '/ai/itinerary?tab=plan&date=2026-12-24&startBranchId=dn');
  assert.equal(link.tripPlanLink({ ...b, status: 'PENDING' }, now), '/ai/itinerary?tab=plan&date=2026-12-24&startBranchId=dn');
  // Once the trip is under way the plan is for today, never a past day.
  assert.equal(link.tripPlanLink({ ...b, status: 'IN_PROGRESS', startAt: '2026-12-19T03:00:00Z' }, now), '/ai/itinerary?tab=plan&date=2026-12-21&startBranchId=dn');
});

test('a pickup day beyond the planner window says when it opens instead of planning another day', () => {
  const now = new Date('2026-12-21T05:00:00Z');
  const at = day => ({ status: 'CONFIRMED', startAt: `${day}T03:00:00Z`, endAt: '2027-12-31T03:00:00Z', pickupBranchId: 'dn' });
  // 90 days after 21/12/2026 is 21/03/2027: still planned; the next day is not.
  assert.equal(link.tripPlanLink(at('2027-03-21'), now), '/ai/itinerary?tab=plan&date=2027-03-21&startBranchId=dn');
  assert.deepEqual(link.tripPlan(at('2027-03-22'), now), { href: null, day: '2027-03-22', opensOn: '2026-12-22' });
  assert.equal(link.tripPlanLink(at('2027-04-01'), now), null);
  assert.equal(link.tripPlan(at('2027-04-01'), now).opensOn, '2027-01-01');
});

test('no link for a trip that is over, cancelled or has no dates', () => {
  const now = new Date('2026-12-21T05:00:00Z');
  const b = { status: 'CONFIRMED', startAt: '2026-12-23T03:00:00Z', endAt: '2026-12-26T03:00:00Z', pickupBranchId: 'dn' };
  for (const status of ['COMPLETED', 'CANCELLED', 'NO_SHOW', 'EXPIRED']) assert.equal(link.tripPlanLink({ ...b, status }, now), null, status);
  assert.equal(link.tripPlanLink({ ...b, status: 'IN_PROGRESS', startAt: '2026-12-10T03:00:00Z', endAt: '2026-12-20T03:00:00Z' }, now), null, 'return day passed');
  assert.equal(link.tripPlanLink({ ...b, startAt: null }, now), null);
  assert.equal(link.tripPlanLink(null, now), null);
});

test('the main menu and footer no longer offer the planner; saved itineraries stay in the avatar menu', async () => {
  handler = () => [];
  await mount({ id: 'u1', role: 'USER', fullName: 'Khách' }, '/', h('div', null, h(Navbar), h(Footer)));
  assert.equal(container.querySelector('a[href="/ai/itinerary"]'), null);
  assert.ok(!/Lập hành trình|Lập lịch trình AI/.test(container.textContent), container.textContent);
  assert.ok(container.querySelector('a[href="/user/bookings"]'));
  await act(async () => container.querySelector('button[aria-expanded]').click());
  assert.ok(container.querySelector('a[href="/user/itineraries"]'), 'saved itineraries are kept');
});

test('the customer opens the suggestion from the booking with its day and branch', async () => {
  const b = booking();
  assert.ok(await openRouteTab(b), 'the trip route tab is shown');
  const section = container.querySelector('[aria-label="Gợi ý lộ trình cho chuyến thuê"]');
  assert.ok(section, 'the booking offers the route suggestion');
  const a = section.querySelector('a');
  assert.equal(a.textContent.trim(), 'Gợi ý lộ trình cho chuyến thuê');
  assert.equal(a.getAttribute('href'), link.tripPlanLink(b));
  assert.match(a.getAttribute('href'), /^\/ai\/itinerary\?tab=plan&date=\d{4}-\d{2}-\d{2}&startBranchId=dn$/);
});

test('a booking further ahead than the planner window explains when the suggestion opens', async () => {
  await openRouteTab(booking({ startAt: iso(Date.now() + 120 * DAY), endAt: iso(Date.now() + 122 * DAY) }));
  const section = container.querySelector('[aria-label="Gợi ý lộ trình cho chuyến thuê"]');
  assert.ok(section);
  assert.equal(section.querySelector('a'), null, 'no link that would plan another day');
  assert.match(section.querySelector('[role="note"]').textContent, /90 ngày tới; bạn mở được từ ngày \d{2}\/\d{2}\/\d{4}/);
});

test('a finished booking offers no suggestion', async () => {
  await openRouteTab(booking({ status: 'COMPLETED', startAt: iso(Date.now() - 5 * DAY), endAt: iso(Date.now() - 3 * DAY) }));
  assert.equal(container.querySelector('[aria-label="Gợi ý lộ trình cho chuyến thuê"]'), null);
});
