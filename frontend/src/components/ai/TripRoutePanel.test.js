import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

let server, Result, Editor, hoursText, coordinatesBody, tripRouteBody, validateTripPlan;
before(async () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ TripRouteResult: Result, hoursText } = await server.ssrLoadModule('/src/components/ai/TripRoutePanel.jsx'));
  ({ default: Editor } = await server.ssrLoadModule('/src/components/branch/BranchCoordinatesEditor.jsx'));
  ({ coordinatesBody, tripRouteBody, validateTripPlan } = await server.ssrLoadModule('/src/api/tripRoutes.js'));
});
after(async () => { await server?.close(); });

const A = { branchId: 'dn', name: 'Đà Nẵng', latitude: 16.0544, longitude: 108.2022 };
const B = { branchId: 'hn', name: 'Huế', latitude: 16.4637, longitude: 107.5909 };
const url = 'https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=16.0544000%2C108.2022000&destination=16.4637000%2C107.5909000&waypoints=16.1572000%2C108.0485000';
const plan = () => ({
  mode: 'ONE_WAY', status: 'VERIFIED', pickup: A, destination: B, date: '2026-12-19',
  mainDistanceMeters: 100000, mainDurationSeconds: 7200, corridorKm: 5,
  candidates: [
    { locationId: 'p1', name: 'Đèo Hải Vân', categoryName: 'Thắng cảnh', latitude: 16.1572, longitude: 108.0485, offRouteKm: 0.2, alongRouteKm: 25,
      detourStatus: 'VERIFIED', detourMeters: 2000, detourSeconds: 200, hoursOnDate: { state: 'CLOSED', intervals: [] } },
    { locationId: 'p2', name: 'Đầm Lập An', categoryName: null, latitude: 16.38, longitude: 107.735, offRouteKm: 1.6, alongRouteKm: 75,
      detourStatus: 'NO_ROUTE', detourMeters: null, detourSeconds: null, hoursOnDate: { state: 'INTERVALS', intervals: [{ start: '07:00', end: '17:30', nextDay: false }] } },
  ],
  stopIds: ['p1'], distanceMeters: 102000, durationSeconds: 7400,
  path: [{ latitude: 16.0544, longitude: 108.2022 }, { latitude: 16.1572, longitude: 108.0485 }, { latitude: 16.4637, longitude: 107.5909 }],
  googleMapsUrl: url, attribution: '© OpenStreetMap contributors; OSRM driving estimate', note: 'Các điểm gợi ý nằm trong 5 km quanh tuyến chính.',
});

test('request body is a booking or two branches and a date, never more than six distinct stops', () => {
  assert.deepEqual(tripRouteBody({ bookingId: 'b1', stopIds: ['x'] }), { bookingId: 'b1', stopIds: ['x'] });
  assert.deepEqual(tripRouteBody({ pickupBranchId: 'dn', returnBranchId: 'hn', date: '2026-12-19' }), { pickupBranchId: 'dn', returnBranchId: 'hn', date: '2026-12-19', stopIds: [] });
  assert.throws(() => tripRouteBody({ pickupBranchId: 'dn', returnBranchId: 'hn' }), /ngày đi/);
  assert.throws(() => tripRouteBody({ bookingId: 'b1', stopIds: ['a', 'a'] }), /một lần/);
  assert.throws(() => tripRouteBody({ bookingId: 'b1', stopIds: ['1', '2', '3', '4', '5', '6', '7'] }), /tối đa 6/);
});

test('a plan with unverified numbers, a foreign link or a broken line is refused', () => {
  assert.equal(validateTripPlan(plan()).status, 'VERIFIED');
  assert.throws(() => validateTripPlan({ ...plan(), googleMapsUrl: 'https://evil.example/maps' }), /Liên kết/);
  assert.throws(() => validateTripPlan({ ...plan(), path: [{ latitude: 200, longitude: 1 }] }), /Đường đi/);
  const guessed = plan(); guessed.candidates[1].detourMeters = 5000;
  assert.throws(() => validateTripPlan(guessed), /chưa kiểm chứng/);
  const failed = { ...plan(), status: 'UNAVAILABLE', candidates: [], stopIds: [], path: [], distanceMeters: null, durationSeconds: null, mainDistanceMeters: null, mainDurationSeconds: null, googleMapsUrl: null };
  assert.equal(validateTripPlan(failed).status, 'UNAVAILABLE');
  assert.throws(() => validateTripPlan({ ...failed, distanceMeters: 1000 }), /chưa kiểm chứng/);
});

test('candidates render with checkbox, detour, hours of the trip date and the Google Maps link', () => {
  const html = renderToStaticMarkup(React.createElement(Result, { plan: plan(), selected: new Set(['p1']), busy: false, onToggle() {}, onRecalculate() {} }));
  assert.match(html, /Đà Nẵng → Huế/);
  assert.match(html, /tuyến chính 100 km, khoảng 120 phút/);
  assert.match(html, /Qua 1 điểm đã chọn: <strong>102 km · khoảng 124 phút lái xe/);
  assert.equal((html.match(/type="checkbox"/g) || []).length, 2);
  assert.match(html, /<input type="checkbox" checked=""/);
  assert.match(html, /Đi vòng thêm 2 km · khoảng 4 phút/);
  assert.match(html, /Đóng cửa ngày này — cân nhắc trước khi chọn/);
  assert.match(html, /Chưa có đường ô tô kiểm chứng tới điểm này/);
  assert.match(html, /Mở 07:00–17:30/);
  assert.match(html, /href="https:\/\/www\.google\.com\/maps\/dir\/\?api=1&amp;travelmode=driving&amp;origin=16\.0544000%2C108\.2022000/);
  assert.match(html, /Mở trên Google Maps/);
  assert.match(html, /<polyline points="[0-9.,\s]+"/);
  assert.match(html, /không phải lịch trình đã lưu/);
  // The unreachable candidate cannot be ticked.
  assert.match(html, /<input type="checkbox" disabled=""/);
});

test('failed routing shows the reason without distance, map or link', () => {
  for (const [status, text] of [['UNAVAILABLE', /không sẵn sàng/], ['NO_ROUTE', /Chưa có tuyến ô tô kiểm chứng/]]) {
    const failed = { ...plan(), status, note: 'OSRM không trả tuyến; không ước lượng thay.', candidates: [], stopIds: [], path: [], distanceMeters: null, durationSeconds: null, googleMapsUrl: null };
    const html = renderToStaticMarkup(React.createElement(Result, { plan: failed, selected: new Set(), busy: false, onToggle() {}, onRecalculate() {} }));
    assert.match(html, text);
    assert.doesNotMatch(html, /Google Maps|polyline|km/);
  }
});

test('round trip without a stop has no link yet and explains why', () => {
  const loop = { ...plan(), mode: 'LOOP', destination: A, stopIds: [], googleMapsUrl: null, distanceMeters: 0, durationSeconds: 0, path: [A, A] };
  loop.candidates = [{ ...loop.candidates[0], detourMeters: 6000, detourSeconds: 600 }];
  const html = renderToStaticMarkup(React.createElement(Result, { plan: loop, selected: new Set(), busy: false, onToggle() {}, onRecalculate() {} }));
  assert.match(html, /Nhận và trả tại Đà Nẵng/);
  assert.match(html, /Đi và về: 6 km/);
  assert.match(html, /Chọn ít nhất một điểm để mở tuyến vòng/);
  assert.doesNotMatch(html, /Mở trên Google Maps/);
});

test('hours text distinguishes unknown, closed, all-day and intervals', () => {
  assert.equal(hoursText(null), 'Giờ mở cửa: chưa xác minh');
  assert.equal(hoursText({ state: 'OPEN_24H', intervals: [] }), 'Mở cả ngày');
  assert.equal(hoursText({ state: 'INTERVALS', intervals: [{ start: '22:00', end: '02:00', nextDay: true }] }), 'Mở 22:00–02:00 (hôm sau)');
});

test('admin coordinates are both or neither, in range and at most seven decimals', () => {
  assert.deepEqual(coordinatesBody('16.0544', '108.2022', 3), { latitude: 16.0544, longitude: 108.2022, expectedVersion: 3 });
  assert.deepEqual(coordinatesBody('', ' ', 3), { latitude: null, longitude: null, expectedVersion: 3 });
  assert.throws(() => coordinatesBody('16.05', '', 3), /cả vĩ độ và kinh độ/);
  assert.throws(() => coordinatesBody('91', '108', 3), /khoảng/);
  assert.throws(() => coordinatesBody('16.123456789', '108', 3), /7 chữ số/);
  assert.throws(() => coordinatesBody('16,05', '108', 3), /7 chữ số/);
  const html = renderToStaticMarkup(React.createElement(Editor, { coordinates: { branchId: 'hn', name: 'Huế', status: 'ACTIVE', latitude: null, longitude: null, version: 2 } }));
  assert.match(html, /Chưa có tọa độ — chưa dùng được gợi ý lộ trình/);
  assert.match(html, /Lưu tọa độ/);
});
