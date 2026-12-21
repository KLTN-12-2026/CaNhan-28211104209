import assert from 'node:assert/strict';
import { before, after, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';
// NV5c (21/12/2026): Staff of the pickup branch proposes another car for a booking whose car is in maintenance; the customer answers.
let dom, vite, Swap, client, createRoot, root, container, handler, requests, saves;
const globals = new Map();
const proposal = { id: 'p1', status: 'PROPOSED', originalVehicleName: 'Toyota Vios', originalPlate: 'DEMO-001', replacementVehicleName: 'Hyundai Accent',
  replacementPlate: 'DEMO-003', replacementSeats: 5, replacementTransmission: 'AUTO', replacementListDailyPrice: 600000, dailyPrice: 650000, total: 1300000,
  reason: 'Xe đang bảo trì phanh', expiresAt: '2026-10-24T03:00:00Z' };
const booking = { id: 'b/1', version: 7, status: 'CONFIRMED', vehicleName: 'Toyota Vios', pickupBranchId: 'dn' };
function deferred() { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; }
before(async () => {
  dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document, navigator: dom.window.navigator, HTMLElement: dom.window.HTMLElement, localStorage: dom.window.localStorage, sessionStorage: dom.window.sessionStorage, Node: dom.window.Node, Event: dom.window.Event, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  ({ createRoot } = await import('react-dom/client'));
  const dir = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root: dir, configFile: `${dir}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ default: Swap } = await vite.ssrLoadModule('/src/components/booking/VehicleSwap.jsx'));
  ({ default: client } = await vite.ssrLoadModule('/src/api/client.js'));
  client.defaults.adapter = async config => { const body = typeof config.data === 'string' ? JSON.parse(config.data) : config.data; requests.push({ ...config, body }); return { config, data: await handler({ ...config, body }), status: 200, statusText: 'OK', headers: {} }; };
});
after(async () => {
  if (root) await act(async () => root.unmount()); await vite?.close();
  for (const [key, value] of globals) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; }
  dom?.window.close();
});
async function mount(props, custom = () => ({})) {
  if (root) await act(async () => root.unmount());
  document.body.replaceChildren(); requests = []; saves = 0; handler = custom;
  container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  await act(async () => root.render(createElement(Swap, { onSaved: () => { saves++; }, ...props })));
}
const button = name => [...container.querySelectorAll('button')].find(e => e.textContent.trim() === name);
const refused = message => { throw Object.assign(Error('x'), { response: { status: 409, data: { message } } }); };

test('the customer sees the unchanged price and accepts once; the answer goes to this proposal with the booking version', async () => {
  const pending = deferred();
  await mount({ booking: { ...booking, vehicleSwap: proposal }, role: 'USER' }, () => pending.promise);
  const card = container.querySelector('[aria-label="Đề xuất đổi xe"]');
  assert.ok(card);
  assert.match(card.textContent, /Hyundai Accent · DEMO-003/);
  assert.match(card.textContent, /650\.000.*\/ngày · tổng 1\.300\.000/);
  assert.match(card.textContent, /giữ nguyên/);
  await act(async () => { button('Đồng ý đổi xe').click(); button('Đang ghi nhận...')?.click(); });
  assert.equal(requests.length, 1, 'single flight');
  assert.equal(requests[0].url, '/bookings/b%2F1/vehicle-swap/p1/accept');
  assert.deepEqual(requests[0].body, { version: 7 });
  assert.equal(button('Không đồng ý').disabled, true);
  await act(async () => pending.resolve({}));
  assert.equal(saves, 1);
});

test('declining posts to decline; a refusal shows the reason and keeps the page', async () => {
  await mount({ booking: { ...booking, vehicleSwap: proposal }, role: 'USER' });
  await act(async () => button('Không đồng ý').click());
  assert.equal(requests[0].url, '/bookings/b%2F1/vehicle-swap/p1/decline');
  assert.equal(saves, 1);
  await mount({ booking: { ...booking, vehicleSwap: proposal }, role: 'USER' }, () => refused('Đề xuất đổi xe đã hết hạn. Vui lòng liên hệ chi nhánh nhận xe.'));
  await act(async () => button('Đồng ý đổi xe').click());
  assert.match(container.textContent, /đã hết hạn/);
  assert.equal(saves, 0);
});

test('the customer sees only the outcome once answered or lapsed, and nothing without a proposal', async () => {
  for (const [status, text] of [['ACCEPTED', /đã đồng ý/], ['DECLINED', /không đồng ý/], ['EXPIRED', /hết hạn/]]) {
    await mount({ booking: { ...booking, vehicleSwap: { ...proposal, status } }, role: 'USER' });
    assert.equal(button('Đồng ý đổi xe'), undefined, status);
    assert.match(container.querySelector('[data-testid="vehicle-swap-status"]').textContent, text);
  }
  await mount({ booking: { ...booking, status: 'CANCELLED', vehicleSwap: proposal }, role: 'USER' });
  assert.equal(button('Đồng ý đổi xe'), undefined, 'a cancelled booking takes no answer');
  await mount({ booking, role: 'USER' });
  assert.equal(container.textContent, '');
});

test('pickup Staff loads the backend candidates, needs a car and a reason, and sends the booking version', async () => {
  await mount({ booking, role: 'STAFF', assignedPickup: true }, c => c.method === 'get'
    ? { dailyPrice: 650000, vehicles: [{ vehicleId: 'v3', name: 'Hyundai Accent', plate: 'DEMO-003', seats: 5, listDailyPrice: 600000 }] } : {});
  assert.equal(requests.length, 0, 'nothing is read before Staff asks');
  await act(async () => button('Tìm xe thay thế').click());
  assert.equal(requests[0].url, '/bookings/b%2F1/vehicle-swap/candidates');
  const submit = button('Gửi đề xuất cho khách');
  assert.equal(submit.disabled, true);
  await act(async () => container.querySelector('input[value="v3"]').click());
  assert.equal(submit.disabled, true, 'a reason is required');
  await act(async () => { const e = container.querySelector('textarea'); Object.getOwnPropertyDescriptor(dom.window.HTMLTextAreaElement.prototype, 'value').set.call(e, ' Xe đang bảo trì phanh '); e.dispatchEvent(new dom.window.Event('input', { bubbles: true })); });
  await act(async () => container.querySelector('form').dispatchEvent(new dom.window.Event('submit', { bubbles: true, cancelable: true })));
  const post = requests.find(r => r.method === 'post');
  assert.equal(post.url, '/bookings/b%2F1/vehicle-swap');
  assert.deepEqual(post.body, { version: 7, replacementVehicleId: 'v3', reason: 'Xe đang bảo trì phanh' });
  assert.equal(saves, 1);
});

test('Staff sees why no car can be offered, and only pickup Staff of a confirmed booking can propose', async () => {
  await mount({ booking, role: 'STAFF', assignedPickup: true }, () => refused('Chỉ đổi xe khi xe của đơn đang bảo trì.'));
  await act(async () => button('Tìm xe thay thế').click());
  assert.match(container.textContent, /Chỉ đổi xe khi xe của đơn đang bảo trì/);
  assert.equal(button('Gửi đề xuất cho khách'), undefined);
  await mount({ booking, role: 'STAFF', assignedPickup: true }, () => ({ dailyPrice: 650000, vehicles: [] }));
  await act(async () => button('Tìm xe thay thế').click());
  assert.match(container.textContent, /hủy đơn do nguyên nhân kinh doanh/);

  await mount({ booking, role: 'STAFF', assignedPickup: false });
  assert.equal(container.textContent, '', 'other branches see nothing');
  await mount({ booking, role: 'ADMIN' });
  assert.equal(container.textContent, '');
  await mount({ booking: { ...booking, vehicleSwap: { ...proposal, status: 'DECLINED' } }, role: 'ADMIN' });
  assert.match(container.textContent, /Khách không đồng ý đổi xe/);
  assert.equal(button('Tìm xe thay thế'), undefined, 'Admin monitors, does not propose');
  await mount({ booking: { ...booking, vehicleSwap: { ...proposal, status: 'ACCEPTED' } }, role: 'STAFF', assignedPickup: true });
  assert.ok(button('Tìm xe thay thế'), 'if the replacement also needs maintenance, Staff may look again; the backend decides');
  await mount({ booking: { ...booking, vehicleSwap: proposal }, role: 'STAFF', assignedPickup: true });
  assert.ok(button('Đề xuất xe khác'), 'an open proposal can be replaced');
});
