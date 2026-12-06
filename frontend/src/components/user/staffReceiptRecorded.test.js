import assert from 'node:assert/strict';
import { after, afterEach, before, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement as h, useState } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';

// TS1-RECEIPTOK (29/11/2026): once Staff records a full DEMO deposit the order becomes CONFIRMED and the receipt
// form is no longer shown; the success message must stay on the deposit card. A rejected receipt shows no success.
let dom, vite, createRoot, Deposit, Router, client, handler;
const roots = [], globals = new Map();
let requests = [];
const pending = {
  id: 'receipt-ok-0001', status: 'PENDING', version: 4, total: 2500000,
  startAt: '2026-10-25T03:00:00Z', expiresAt: '2026-10-24T05:00:00Z',
  vehicleName: 'Xe fixture', customerName: 'Khách fixture', pickupBranchId: 'branch-pickup',
  deposit: { required: true, amount: 600000, method: 'DEMO_QR_MANUAL', approvedAt: '2026-10-24T03:00:00Z',
    paymentDueAt: '2026-10-24T03:30:00Z', reviewDueAt: '2026-10-24T04:00:00Z', originalHoldUntil: '2026-10-24T05:00:00Z',
    reportedAt: '2026-10-24T03:10:00Z', appliedAmount: 0, receivedAmount: 0, missingAmount: 600000, excessAmount: 0 },
};
const confirmed = { ...pending, status: 'CONFIRMED', version: 5,
  deposit: { ...pending.deposit, appliedAmount: 600000, receivedAmount: 600000, missingAmount: 0 } };

before(async () => {
  dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'http://localhost' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document, navigator: dom.window.navigator,
    localStorage: dom.window.localStorage, sessionStorage: dom.window.sessionStorage, HTMLElement: dom.window.HTMLElement,
    Node: dom.window.Node, Event: dom.window.Event, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key));
    Object.defineProperty(globalThis, key, { configurable: true, writable: true, value });
  }
  createRoot = (await import('react-dom/client')).createRoot;
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root, server: { middlewareMode: true, hmr: false }, appType: 'custom', logLevel: 'error' });
  ({ default: Deposit } = await vite.ssrLoadModule('/src/components/user/BookingDeposit.jsx'));
  ({ MemoryRouter: Router } = await vite.ssrLoadModule('react-router-dom'));
  ({ default: client } = await vite.ssrLoadModule('/src/api/client.js'));
  client.defaults.adapter = async config => {
    const body = typeof config.data === 'string' ? JSON.parse(config.data) : config.data;
    requests.push({ ...config, body });
    try { return { config, data: await handler({ ...config, body }), status: 200, statusText: 'OK', headers: {} }; }
    catch (e) { e.config = config; throw e; }
  };
});
afterEach(async () => { for (const r of roots.splice(0)) await act(async () => r.unmount()); document.body.replaceChildren(); requests = []; });
after(async () => {
  await vite?.close(); dom?.window.close();
  for (const [key, d] of globals) { if (d) Object.defineProperty(globalThis, key, d); else delete globalThis[key]; }
});

// The order page: reloading reads the order the server holds now.
let server;
function Page() {
  const [booking, setBooking] = useState(pending);
  return h(Router, null, h(Deposit, { booking, role: 'STAFF', assignedPickup: true, reload: () => setBooking(server.order), now: Date.parse('2026-10-24T03:20:00Z') }));
}
async function mount() {
  const container = document.createElement('div'); document.body.append(container);
  const root = createRoot(container); roots.push(root);
  await act(async () => root.render(h(Page)));
  return container;
}
const buttonIn = (view, name) => [...view.querySelectorAll('button')].find(b => b.textContent.trim() === name);
async function type(view, label, value) {
  await act(async () => {
    const input = [...view.querySelectorAll('label')].find(l => l.querySelector('span')?.textContent === label).querySelector('input');
    Object.getOwnPropertyDescriptor(dom.window.HTMLInputElement.prototype, 'value').set.call(input, value);
    input.dispatchEvent(new dom.window.Event('input', { bubbles: true }));
  });
}
async function fillAndConfirm(view) {
  for (const [label, value] of [['Mã tham chiếu giao dịch', 'DEMO-2320'], ['Số tiền thực nhận (VND)', '600000'],
    ['Thời điểm chuyển (giờ VN)', '2026-10-24T10:15'], ['Tài khoản nguồn', 'DEMO-KHACH']]) await type(view, label, value);
  await act(async () => view.querySelector('[aria-label="Ghi nhận cọc chuyển khoản"] input[type="checkbox"]').click());
  await act(async () => buttonIn(view, 'Xác minh và ghi nhận').click());
}

test('TS1-RECEIPTOK the first button only asks; the second records, and success stays after the order is confirmed', async () => {
  let payload;
  server = { order: pending };
  handler = c => {
    if (c.method === 'post') { payload = c.body; server.order = confirmed; return {}; }
    if (c.url.endsWith('/deposit')) return { refunds: [], events: [], payments: payload ? [{ bookingId: pending.id, status: 'SUCCEEDED', id: 'p1',
      amount: payload.amountVnd, providerTransaction: payload.transactionRef, idempotencyKey: payload.idempotencyKey,
      transferTime: payload.transferTime, sourceAccount: payload.sourceAccount, transferNote: payload.transferNote }] : [] };
    return { booking: server.order };
  };
  const view = await mount();
  await fillAndConfirm(view);
  assert.equal(requests.filter(r => r.method === 'post').length, 0, 'the first button does not record');
  assert.match(view.querySelector('[role="dialog"]').textContent, /Chưa ghi nhận\. Bấm “Xác nhận ghi nhận khoản cọc” bên dưới để hoàn tất\./);
  assert.equal(view.querySelector('[aria-label="Kết quả ghi nhận cọc"]'), null);

  await act(async () => buttonIn(view, 'Xác nhận ghi nhận khoản cọc').click());
  assert.equal(requests.filter(r => r.method === 'post').length, 1);
  assert.equal(payload.amountVnd, 600000);
  assert.equal(view.querySelector('[aria-label="Ghi nhận cọc chuyển khoản"]'), null, 'the confirmed order no longer shows the receipt form');
  const result = view.querySelector('[aria-label="Kết quả ghi nhận cọc"]');
  assert.ok(result, 'the success message stays on the deposit card');
  assert.equal(result.getAttribute('role'), 'status');
  const text = result.textContent.replace(/\s/g, ' ');
  assert.match(text, /Ghi nhận cọc thành công/);
  assert.match(text, /Đã ghi nhận khoản chuyển 600\.000 ₫ · Tham chiếu DEMO-2320\. Đơn đã xác nhận\./);
});

// RT-FIX-RECEIPT (F1): the real order page shows a skeleton while it reloads, which unmounts the deposit card.
// The page keeps the recorded message and hands it back to the remounted card.
function ReloadingPage() {
  const [state, setState] = useState({ booking: pending, loading: false });
  const [recorded, setRecorded] = useState({ bookingId: null, text: '' });
  const reload = () => {
    setState(s => ({ ...s, loading: true }));
    setTimeout(() => setState({ booking: server.order, loading: false }), 0);
  };
  return h(Router, null, state.loading ? h('p', null, 'Đang tải…') : h(Deposit, { key: 'deposit-' + state.booking.id,
    booking: state.booking, role: 'STAFF', assignedPickup: true, reload, now: Date.parse('2026-10-24T03:20:00Z'),
    recorded, onRecorded: setRecorded }));
}
async function mountReloading() {
  const container = document.createElement('div'); document.body.append(container);
  const root = createRoot(container); roots.push(root);
  await act(async () => root.render(h(ReloadingPage)));
  return container;
}
function recordingHandler() {
  let payload;
  return c => {
    if (c.method === 'post') { payload = c.body; server.order = confirmed; return {}; }
    if (c.url.endsWith('/deposit')) return { refunds: [], events: [], payments: payload ? [{ bookingId: pending.id, status: 'SUCCEEDED', id: 'p1',
      amount: payload.amountVnd, providerTransaction: payload.transactionRef, idempotencyKey: payload.idempotencyKey,
      transferTime: payload.transferTime, sourceAccount: payload.sourceAccount, transferNote: payload.transferNote }] : [] };
    return { booking: server.order };
  };
}

test('RT-FIX-RECEIPT success stays when the page unmounts the deposit card while the order reloads', async () => {
  server = { order: pending };
  handler = recordingHandler();
  const view = await mountReloading();
  await fillAndConfirm(view);
  await act(async () => buttonIn(view, 'Xác nhận ghi nhận khoản cọc').click());
  await act(async () => { await new Promise(r => setTimeout(r, 20)); });
  assert.equal(requests.filter(r => r.method === 'post').length, 1);
  assert.equal(view.textContent.includes('Đang tải…'), false, 'the reload finished and the card was mounted again');
  assert.equal(view.querySelector('[aria-label="Ghi nhận cọc chuyển khoản"]'), null);
  const result = view.querySelector('[aria-label="Kết quả ghi nhận cọc"]');
  assert.ok(result, 'the success message survives the remount');
  assert.match(result.textContent.replace(/\s/g, ' '), /Ghi nhận cọc thành công.*Đã ghi nhận khoản chuyển 600\.000 ₫ · Tham chiếu DEMO-2320\. Đơn đã xác nhận\./);
});

test('RT-FIX-RECEIPT a message kept for another order is not shown', async () => {
  server = { order: confirmed };
  handler = c => (c.url.endsWith('/deposit') ? { refunds: [], events: [], payments: [] } : { booking: confirmed });
  const container = document.createElement('div'); document.body.append(container);
  const root = createRoot(container); roots.push(root);
  await act(async () => root.render(h(Router, null, h(Deposit, { booking: confirmed, role: 'STAFF', assignedPickup: true, reload: () => {},
    now: Date.parse('2026-10-24T03:20:00Z'), recorded: { bookingId: 'other-order', text: 'Đã ghi nhận khoản chuyển 1 ₫' }, onRecorded: () => {} }))));
  assert.equal(container.querySelector('[aria-label="Kết quả ghi nhận cọc"]'), null);
  assert.doesNotMatch(container.textContent, /Ghi nhận cọc thành công/);
});

test('TS1-RECEIPTOK a rejected receipt shows the reason and never a success message', async () => {
  server = { order: pending };
  handler = c => {
    if (c.method === 'post') { const e = new Error('rejected'); e.response = { status: 400, data: { message: 'Thời điểm chuyển không hợp lệ.' } }; throw e; }
    if (c.url.endsWith('/deposit')) return { refunds: [], events: [], payments: [] };
    return { booking: server.order };
  };
  const view = await mount();
  await fillAndConfirm(view);
  await act(async () => buttonIn(view, 'Xác nhận ghi nhận khoản cọc').click());
  assert.equal(requests.filter(r => r.method === 'post').length, 1);
  assert.match(view.textContent, /Thời điểm chuyển không hợp lệ\./);
  assert.ok(view.querySelector('[aria-label="Ghi nhận cọc chuyển khoản"]'), 'the form stays so Staff can correct it');
  assert.equal(view.querySelector('[aria-label="Kết quả ghi nhận cọc"]'), null);
  assert.doesNotMatch(view.textContent, /Ghi nhận cọc thành công|Đơn đã xác nhận/);
});
