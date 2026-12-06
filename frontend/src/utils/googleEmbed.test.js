import { test } from 'node:test';
import assert from 'node:assert/strict';
import { URL } from 'node:url';
import { EMBED_BASE, MOBILE_LINK_WAYPOINTS, chosenStops, googleEmbedKey, googleEmbedUrl } from './googleEmbed.js';

const KEY = 'AIzaTestOnlyEmbedKey_1234567890abcdefg';
const A = { branchId: 'dn', name: 'Đà Nẵng', latitude: 16.0544, longitude: 108.2022 };
const B = { branchId: 'hn', name: 'Huế', latitude: 16.4637, longitude: 107.5909 };
const c = (id, latitude, longitude) => ({ locationId: id, latitude, longitude, detourStatus: 'VERIFIED' });
const plan = (over = {}) => ({ mode: 'ONE_WAY', status: 'VERIFIED', pickup: A, destination: B,
  candidates: [c('p1', 16.1572, 108.0485), c('p2', 16.38, 107.735)], stopIds: [], ...over });
const params = (url) => Object.fromEntries(new URL(url).searchParams);

test('the browser key comes from VITE_GOOGLE_MAPS_EMBED_KEY and anything malformed is ignored', () => {
  assert.equal(googleEmbedKey({ VITE_GOOGLE_MAPS_EMBED_KEY: ` ${KEY} ` }), KEY);
  assert.equal(googleEmbedKey({}), '', 'no key → no embedded map');
  assert.equal(googleEmbedKey({ VITE_GOOGLE_MAPS_EMBED_KEY: 'short' }), '');
  assert.equal(googleEmbedKey({ VITE_GOOGLE_MAPS_EMBED_KEY: `${KEY}&q=evil` }), '', 'the key cannot inject parameters');
});

test('directions embed uses the pickup, return and chosen stops in route order', () => {
  const url = googleEmbedUrl(plan({ stopIds: ['p2', 'p1'] }), KEY);
  assert.ok(url.startsWith(`${EMBED_BASE}directions?`), url);
  const p = params(url);
  assert.equal(p.key, KEY);
  assert.equal(p.origin, '16.0544000,108.2022000');
  assert.equal(p.destination, '16.4637000,107.5909000');
  assert.equal(p.mode, 'driving');
  assert.equal(p.waypoints, '16.3800000,107.7350000|16.1572000,108.0485000', 'the order of plan.stopIds (as routed by the backend)');
  assert.equal(params(googleEmbedUrl(plan(), KEY)).waypoints, undefined, 'no stops → no waypoints');
  assert.deepEqual(chosenStops(plan({ stopIds: ['p1', 'gone'] })).map((s) => s.locationId), ['p1'], 'an id not among the candidates is dropped');
});

test('a round trip without stops shows the branch area; with stops it loops back', () => {
  const view = googleEmbedUrl(plan({ mode: 'LOOP', destination: A }), KEY);
  assert.ok(view.startsWith(`${EMBED_BASE}view?`));
  assert.equal(params(view).center, '16.0544000,108.2022000');
  const loop = params(googleEmbedUrl(plan({ mode: 'LOOP', destination: A, stopIds: ['p1'] }), KEY));
  assert.equal(loop.origin, loop.destination);
  assert.equal(loop.waypoints, '16.1572000,108.0485000');
});

test('no map without a key or without a verified route', () => {
  assert.equal(googleEmbedUrl(plan(), ''), null);
  assert.equal(googleEmbedUrl({ ...plan(), status: 'NO_ROUTE' }, KEY), null);
  assert.equal(googleEmbedUrl(null, KEY), null);
  assert.equal(MOBILE_LINK_WAYPOINTS, 3);
});
