import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';

// TS1-SIDEBAR (29/11/2026): on wide screens the Staff work bar stays put while the work page scrolls, as in Admin.
let server, StaffLayout, AdminLayout, Sidebar, AuthContext;
const root = fileURLToPath(new URL('../..', import.meta.url));
before(async () => {
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  StaffLayout = (await server.ssrLoadModule('/src/layouts/StaffLayout.jsx')).default;
  AdminLayout = (await server.ssrLoadModule('/src/layouts/AdminLayout.jsx')).default;
  Sidebar = (await server.ssrLoadModule('/src/components/common/Sidebar.jsx')).default;
  AuthContext = (await server.ssrLoadModule('/src/context/AuthContext.jsx')).default;
});
after(() => server?.close());

const auth = { user: { username: 'synthetic', role: 'STAFF' }, logout: async () => {}, logoutWarning: null };
const render = (Layout, path) => renderToStaticMarkup(React.createElement(AuthContext.Provider, { value: auth },
  React.createElement(MemoryRouter, { initialEntries: [path] }, React.createElement(Layout))));
const asideClass = html => html.match(/<aside class="([^"]*)"/)[1].split(/\s+/);

test('TS1-SIDEBAR the Staff work bar sticks to the top of a wide screen and scrolls on its own', () => {
  const html = render(StaffLayout, '/staff/queue');
  const classes = asideClass(html);
  for (const c of ['lg:sticky', 'lg:top-0', 'lg:h-screen', 'lg:self-start', 'lg:overflow-y-auto']) assert.ok(classes.includes(c), c);
  assert.ok(!classes.includes('sticky'), 'narrow screens keep the bar in the page flow');
  assert.match(html, /Hàng đợi đơn duyệt/);
  assert.match(html, /Nhận trả xe/);
});

test('TS1-SIDEBAR Admin keeps its own fixed workspace: only the work area scrolls', () => {
  const classes = asideClass(render(AdminLayout, '/admin'));
  assert.ok(!classes.includes('lg:sticky'), 'Admin does not need the Staff sticky classes');
  const html = render(AdminLayout, '/admin');
  assert.match(html, /<main class="admin-main" data-workspace-scroll="(true)?">/);
  const css = readFileSync(`${root}/src/index.css`, 'utf8');
  const shell = css.match(/\.admin-shell \{[^}]*\}/)[0];
  assert.match(shell, /height: 100dvh;/);
  assert.match(shell, /overflow: hidden;/);
  assert.match(css, /\.admin-workspace > aside \{[^}]*overflow-y: auto;/);
  assert.match(css, /\.admin-main \{[^}]*overflow-y: auto;/);
});

test('TS1-SIDEBAR a sidebar without extra classes renders as before', () => {
  const html = renderToStaticMarkup(React.createElement(MemoryRouter, null, React.createElement(Sidebar, { title: 'T', items: [] })));
  assert.equal(html.match(/<aside class="([^"]*)"/)[1], 'w-full shrink-0 border-b border-slate-200 bg-slate-900 text-slate-200 lg:min-h-full lg:w-64 lg:border-b-0 lg:border-r lg:border-slate-800');
});
