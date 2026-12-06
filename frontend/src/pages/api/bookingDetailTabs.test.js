import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement as h } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';

// RT-TABS: the booking detail is split into tabs; status, warnings and the staff action column stay outside them.
let dom, vite, root, container, createRoot, Router, Routes, Route, Auth, Detail, List, client;
let handler;
const globals = new Map();
const due = { policy: 'rental-balance-v1', dueAmount: 1300000, status: 'DUE', demo: true, recorded: null };
const base = { id: 'b1', version: 7, status: 'CONFIRMED', total: 1300000, rentalTotal: 1300000, oneWayFee: 0, vehicleName: 'Xe fixture', customerName: 'Khách fixture', pickupName: 'KDrive Đà Nẵng', returnName: 'KDrive Đà Nẵng', pickupBranchId: 'dn', returnBranchId: 'dn', createdAt: '2020-01-01T00:00:00Z', policyVersion: 'rental-2026-09-28', deposit: { required: false, amount: 0 }, rentalBalance: due,
  startAt: new Date(Date.now() - 3600000).toISOString(), endAt: new Date(Date.now() + 86400000).toISOString() };
const license = { id: 'lic-1', version: 2, licenseNumber: '790123456789', scheme: 'VN_2025', licenseClass: 'B', expiresOn: '2030-12-31', automaticOnly: false, status: 'VERIFIED', photos: { front: true, back: true, status: 'PENDING' } };
const handoverRecord = { kind: 'HANDOVER', occurred_at: '2026-12-01T03:00:00Z', condition_note: 'Xe sạch, đủ giấy tờ', odometer_km: null, maintenance: false };

before(async () => {
  dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document, navigator: dom.window.navigator, HTMLElement: dom.window.HTMLElement, localStorage: dom.window.localStorage, sessionStorage: dom.window.sessionStorage, Node: dom.window.Node, Event: dom.window.Event, MutationObserver: dom.window.MutationObserver, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  ({ createRoot } = await import('react-dom/client'));
  ({ MemoryRouter: Router, Routes, Route } = await import('react-router-dom'));
  const dir = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root: dir, configFile: `${dir}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ ApiBookingDetailPage: Detail, ApiBookingListPage: List } = await vite.ssrLoadModule('/src/pages/api/ApiScreens.jsx'));
  ({ default: Auth } = await vite.ssrLoadModule('/src/context/AuthContext.jsx'));
  ({ default: client } = await vite.ssrLoadModule('/src/api/client.js'));
  client.defaults.adapter = async config => ({ config, data: await handler(config), status: 200, statusText: 'OK', headers: {} });
});
after(async () => {
  if (root) await act(async () => root.unmount()); await vite?.close();
  for (const [key, value] of globals) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; }
  dom?.window.close();
});

async function mountDetail(role, booking, extra = {}, search = '') {
  const area = role === 'USER' ? 'user' : role === 'ADMIN' ? 'admin' : 'staff';
  handler = config => {
    if (config.url === '/me/branches') return ['dn'];
    if (config.url === '/bookings/b1') return { booking, history: [], records: [], ...extra };
    if (config.url.includes('/review')) return null;
    return [];
  };
  if (root) await act(async () => root.unmount());
  document.body.replaceChildren(); container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  await act(async () => root.render(h(Router, { initialEntries: [`/${area}/bookings/b1${search}`] },
    h(Auth.Provider, { value: { user: { id: 'x1', role } } },
      h(Routes, null, h(Route, { path: `/${area}/bookings/:bookingId`, element: h(Detail, { area }) }))))));
}
const tabs = () => [...container.querySelectorAll('[role="tab"]')];
const tab = name => tabs().find(t => t.textContent === name);
const panelOf = el => el?.closest('[role="tabpanel"]') ?? null;
const panelFor = name => container.querySelector(`#${CSS.escape(tab(name).getAttribute('aria-controls'))}`);
const CSS = { escape: s => s.replace(/[^\w-]/g, c => `\\${c}`) };
const heading = text => [...container.querySelectorAll('h2')].find(x => x.textContent.trim() === text);

test('customer: "Thông tin đơn thuê" is open first and the trip route waits in its own tab', async () => {
  await mountDetail('USER', base);
  const list = container.querySelector('[role="tablist"]');
  assert.equal(list.getAttribute('aria-label'), 'Phần của đơn thuê');
  assert.deepEqual(tabs().map(t => t.textContent), ['Thông tin đơn thuê', 'Lộ trình chuyến đi']);
  assert.equal(tab('Thông tin đơn thuê').getAttribute('aria-selected'), 'true');
  assert.equal(panelOf(heading('Thông tin thuê')).hidden, false);
  assert.equal(panelOf(container.querySelector('section[aria-label="Lịch thanh toán"]')), panelFor('Thông tin đơn thuê'), 'payments stay in the booking information tab');
  const route = container.querySelector('section[aria-label="Gợi ý lộ trình"]');
  assert.equal(panelOf(route), panelFor('Lộ trình chuyến đi'));
  assert.equal(panelOf(route).hidden, true);
  await act(async () => tab('Lộ trình chuyến đi').click());
  assert.equal(panelOf(route).hidden, false);
  assert.equal(panelFor('Thông tin đơn thuê').hidden, true);
  assert.ok(heading('Thông tin thuê').isConnected, 'switching tabs keeps the other tab mounted');
});

test('customer: no route tab once the trip is over, and no tab bar for a single section', async () => {
  await mountDetail('USER', { ...base, status: 'COMPLETED' });
  assert.equal(container.querySelector('[role="tablist"]'), null);
  assert.equal(container.querySelector('section[aria-label="Gợi ý lộ trình"]'), null);
  assert.ok(heading('Thông tin thuê'), 'the booking information is shown directly');
});

test('staff: overview, payment, handover & licence and incident tabs; the action column stays visible', async () => {
  await mountDetail('STAFF', base, { license });
  assert.deepEqual(tabs().map(t => t.textContent), ['Tổng quan', 'Thanh toán', 'Giao–nhận & GPLX', 'Sự cố']);
  assert.equal(panelOf(heading('Thông tin thuê')), panelFor('Tổng quan'));
  assert.equal(panelFor('Tổng quan').hidden, false);
  assert.equal(panelOf(container.querySelector('section[aria-label="Lịch thanh toán"]')), panelFor('Thanh toán'));
  assert.equal(panelOf(container.querySelector('section[aria-label="Phần tiền thuê còn lại"]')), panelFor('Thanh toán'));
  assert.equal(panelOf(heading('GPLX khách hàng')), panelFor('Giao–nhận & GPLX'));
  assert.equal(container.querySelector('section[aria-label="Gợi ý lộ trình"]'), null, 'no trip route for staff');
  const form = heading('Thao tác được phép')?.closest('form');
  assert.ok(form, 'staff actions are offered');
  assert.equal(panelOf(form), null, 'the action form is outside every tab');
  const select = [...form.querySelectorAll('select')].find(s => [...s.options].some(o => o.value === 'IN_PROGRESS'));
  await act(async () => {
    Object.getOwnPropertyDescriptor(dom.window.HTMLSelectElement.prototype, 'value').set.call(select, 'IN_PROGRESS');
    select.dispatchEvent(new dom.window.Event('change', { bubbles: true }));
  });
  assert.match(form.textContent, /ở khối "Phần tiền thuê còn lại" \(tab Thanh toán\) trước/, 'the blocked handover points to the payment tab');
  await act(async () => tab('Sự cố').click());
  assert.equal(panelFor('Sự cố').hidden, false);
  assert.equal(panelFor('Tổng quan').hidden, true);
});

test('staff/admin: the handover tab appears only with a licence or handover records', async () => {
  await mountDetail('STAFF', base);
  assert.deepEqual(tabs().map(t => t.textContent), ['Tổng quan', 'Thanh toán', 'Sự cố']);
  await mountDetail('ADMIN', { ...base, status: 'IN_PROGRESS' }, { records: [handoverRecord] });
  assert.deepEqual(tabs().map(t => t.textContent), ['Tổng quan', 'Thanh toán', 'Giao–nhận & GPLX', 'Sự cố']);
  assert.equal(panelOf(heading('Biên bản giao nhận')), panelFor('Giao–nhận & GPLX'));
  assert.equal(heading('GPLX khách hàng'), undefined, 'the licence block is staff-only');
});

test('the open tab survives a reload of the order (the body is unmounted while it loads)', async () => {
  await mountDetail('STAFF', base, { license });
  await act(async () => tab('Thanh toán').click());
  const reload = [...container.querySelectorAll('button')].find(b => b.textContent === 'Tải lại đơn');
  await act(async () => reload.click());
  assert.equal(tab('Thanh toán').getAttribute('aria-selected'), 'true');
  assert.equal(panelFor('Thanh toán').hidden, false);
  await mountDetail('USER', base);
  await act(async () => tab('Lộ trình chuyến đi').click());
  await act(async () => [...container.querySelectorAll('button')].find(b => b.textContent === 'Tải lại đơn').click());
  assert.equal(tab('Lộ trình chuyến đi').getAttribute('aria-selected'), 'true');
});

// RT-ROUTE-BTN: the customer's order list offers a direct way to the route tab, after the price and "Chi tiết".
const listCalls = [];
async function mountList(area, bookings) {
  listCalls.length = 0;
  handler = config => { listCalls.push(config.url); return config.url === '/me/branches' ? ['dn'] : bookings; };
  if (root) await act(async () => root.unmount());
  document.body.replaceChildren(); container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  await act(async () => root.render(h(Router, { initialEntries: [`/${area}/bookings`] },
    h(Auth.Provider, { value: { user: { id: 'x1', role: area === 'user' ? 'USER' : 'STAFF' } } }, h(List, { area })))));
}
const cardOf = id => [...container.querySelectorAll('article')].find(a => a.textContent.includes(id));

test('order list: price, "Chi tiết", then "Lộ trình chuyến đi" only for orders that still have a trip', async () => {
  const orders = ['PENDING', 'CONFIRMED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED', 'EXPIRED']
    .map((status, i) => ({ ...base, id: `order-${status}`, status, createdAt: `2026-11-0${i + 1}T00:00:00Z` }));
  await mountList('user', orders);
  for (const order of orders) {
    const card = cardOf(order.id);
    assert.ok(card, order.id);
    const actions = [...card.querySelectorAll('strong, a')].map(el => el.textContent.replace(/\s+/g, ' ').trim()).filter(t => t);
    const routeExpected = ['PENDING', 'CONFIRMED', 'IN_PROGRESS'].includes(order.status);
    const tail = actions.slice(actions.indexOf('Chi tiết') - 1);
    assert.deepEqual(tail, routeExpected ? ['1.300.000 ₫', 'Chi tiết', 'Lộ trình chuyến đi'] : ['1.300.000 ₫', 'Chi tiết'], order.status);
    const route = [...card.querySelectorAll('a')].find(a => a.textContent === 'Lộ trình chuyến đi');
    if (routeExpected) assert.equal(route.getAttribute('href'), `/user/bookings/${order.id}?tab=route`);
  }
  assert.ok(listCalls.length > 0 && !listCalls.some(url => url.includes('trip-route')), 'the list never asks for a route');
});

test('staff order list has no route shortcut', async () => {
  await mountList('staff', [{ ...base, id: 'order-staff', status: 'CONFIRMED' }]);
  assert.ok(cardOf('order-staff'));
  assert.equal([...container.querySelectorAll('a')].find(a => a.textContent === 'Lộ trình chuyến đi'), undefined);
});

test('"?tab=route" opens the route tab; without a route tab the booking information is shown', async () => {
  await mountDetail('USER', base, {}, '?tab=route');
  assert.equal(tab('Lộ trình chuyến đi').getAttribute('aria-selected'), 'true');
  assert.equal(panelOf(container.querySelector('section[aria-label="Gợi ý lộ trình"]')).hidden, false);
  assert.equal(panelFor('Thông tin đơn thuê').hidden, true);
  await act(async () => tab('Thông tin đơn thuê').click());
  assert.equal(tab('Thông tin đơn thuê').getAttribute('aria-selected'), 'true', 'the customer can still switch back');

  await mountDetail('USER', { ...base, status: 'COMPLETED' }, {}, '?tab=route');
  assert.equal(container.querySelector('section[aria-label="Gợi ý lộ trình"]'), null);
  assert.ok(heading('Thông tin thuê'), 'a finished order falls back to its information');

  await mountDetail('USER', base, {}, '?tab=other');
  assert.equal(tab('Thông tin đơn thuê').getAttribute('aria-selected'), 'true', 'unknown tab values are ignored');
});
