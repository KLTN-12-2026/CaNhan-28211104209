import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { fileURLToPath, URL } from 'node:url';
import { act, createElement, useState } from 'react';
import { JSDOM } from 'jsdom';
import { createServer } from 'vite';

const globals = new Map();
let dom, vite, Tabs, createRoot, root, container;

before(async () => {
  dom = new JSDOM('<!doctype html><body></body>', { url: 'http://localhost/' });
  for (const [key, value] of Object.entries({ window: dom.window, document: dom.window.document,
    navigator: dom.window.navigator, HTMLElement: dom.window.HTMLElement, Node: dom.window.Node,
    Event: dom.window.Event, IS_REACT_ACT_ENVIRONMENT: true })) {
    globals.set(key, Object.getOwnPropertyDescriptor(globalThis, key));
    Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  }
  ({ createRoot } = await import('react-dom/client'));
  const frontendRoot = fileURLToPath(new URL('../../..', import.meta.url));
  vite = await createServer({ root: frontendRoot, configFile: `${frontendRoot}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ default: Tabs } = await vite.ssrLoadModule('/src/components/common/Tabs.jsx'));
});

after(async () => {
  if (root) await act(async () => root.unmount());
  await vite?.close();
  for (const [key, descriptor] of globals) {
    if (descriptor) Object.defineProperty(globalThis, key, descriptor); else delete globalThis[key];
  }
  dom?.window.close();
});

async function mount(element) {
  if (root) await act(async () => root.unmount());
  document.body.replaceChildren();
  container = document.createElement('div'); document.body.append(container); root = createRoot(container);
  await act(async () => root.render(element));
}
const tabs = () => [...container.querySelectorAll('[role="tab"]')];
const panels = () => [...container.querySelectorAll('[role="tabpanel"]')];
const visible = () => panels().filter((p) => !p.hidden);
const press = async (key) => act(async () => {
  document.activeElement.dispatchEvent(new dom.window.KeyboardEvent('keydown', { key, bubbles: true }));
});

const three = (extra = {}) => [
  { id: 'info', label: 'Thông tin', content: createElement('input', { 'aria-label': 'Ghi chú' }) },
  { id: 'route', label: 'Lộ trình', content: createElement('p', null, 'Bản đồ') },
  { id: 'pay', label: 'Thanh toán', content: createElement('p', null, 'Tiền cọc'), ...extra },
];

test('tablist, tabs and panels are linked with ARIA and only the active panel is visible', async () => {
  await mount(createElement(Tabs, { label: 'Phần của đơn', tabs: three() }));
  const list = container.querySelector('[role="tablist"]');
  assert.equal(list.getAttribute('aria-label'), 'Phần của đơn');
  assert.deepEqual(tabs().map((t) => t.textContent), ['Thông tin', 'Lộ trình', 'Thanh toán']);
  assert.deepEqual(tabs().map((t) => t.getAttribute('aria-selected')), ['true', 'false', 'false']);
  assert.deepEqual(tabs().map((t) => t.tabIndex), [0, -1, -1], 'roving tabindex: only the active tab is in the Tab order');
  tabs().forEach((tab, i) => {
    const panel = panels()[i];
    assert.equal(tab.getAttribute('aria-controls'), panel.id);
    assert.equal(panel.getAttribute('aria-labelledby'), tab.id);
  });
  assert.equal(visible().length, 1);
  assert.ok(visible()[0].querySelector('input'));
});

test('clicking a tab shows its panel and the other panels stay mounted with their state', async () => {
  await mount(createElement(Tabs, { label: 'Phần', tabs: three() }));
  const input = container.querySelector('input');
  input.value = 'giữ nguyên';
  await act(async () => tabs()[1].click());
  assert.equal(tabs()[1].getAttribute('aria-selected'), 'true');
  assert.equal(visible()[0].textContent, 'Bản đồ');
  assert.ok(input.isConnected, 'the hidden panel is not unmounted');
  await act(async () => tabs()[0].click());
  assert.equal(container.querySelector('input').value, 'giữ nguyên');
});

test('arrow keys wrap around, Home and End jump, and focus follows the active tab', async () => {
  await mount(createElement(Tabs, { label: 'Phần', tabs: three() }));
  tabs()[0].focus();
  await press('ArrowRight');
  assert.equal(document.activeElement, tabs()[1]);
  assert.equal(tabs()[1].getAttribute('aria-selected'), 'true');
  await press('End');
  assert.equal(document.activeElement, tabs()[2]);
  await press('ArrowRight');
  assert.equal(document.activeElement, tabs()[0], 'wraps to the first tab');
  await press('ArrowLeft');
  assert.equal(document.activeElement, tabs()[2], 'wraps to the last tab');
  await press('Home');
  assert.equal(tabs()[0].getAttribute('aria-selected'), 'true');
  await press('a');
  assert.equal(tabs()[0].getAttribute('aria-selected'), 'true', 'other keys do nothing');
});

test('hidden tabs are left out, defaultValue opens a tab, and an unknown value falls back to the first', async () => {
  await mount(createElement(Tabs, { label: 'Phần', tabs: three({ hidden: true }), defaultValue: 'route' }));
  assert.deepEqual(tabs().map((t) => t.textContent), ['Thông tin', 'Lộ trình']);
  assert.equal(visible()[0].textContent, 'Bản đồ');
  await mount(createElement(Tabs, { label: 'Phần', tabs: three(), defaultValue: 'nope' }));
  assert.equal(tabs()[0].getAttribute('aria-selected'), 'true');
  await mount(createElement(Tabs, { label: 'Phần', tabs: [] }));
  assert.equal(container.querySelector('[role="tablist"]'), null, 'nothing to show → no empty tablist');
  const [first, , third] = three();
  await mount(createElement(Tabs, { label: 'Phần', tabs: [first, { ...third, hidden: true }] }));
  assert.equal(container.querySelector('[role="tablist"]'), null, 'a single section left → no tab bar');
  assert.equal(container.querySelector('[role="tabpanel"]'), null);
  assert.ok(container.querySelector('input'), 'but its content is shown');
});

test('controlled mode reports the chosen tab and follows the parent value', async () => {
  const seen = [];
  function Parent() {
    const [value, setValue] = useState('pay');
    return createElement(Tabs, { label: 'Phần', tabs: three(), value, onChange: (id) => { seen.push(id); setValue(id); } });
  }
  await mount(createElement(Parent));
  assert.equal(visible()[0].textContent, 'Tiền cọc');
  await act(async () => tabs()[0].click());
  assert.deepEqual(seen, ['info']);
  assert.equal(tabs()[0].getAttribute('aria-selected'), 'true');
});
