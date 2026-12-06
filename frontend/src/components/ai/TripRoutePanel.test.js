import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

let server, Result, Editor, hoursText, arrivalText, coordinatesBody, tripRouteBody, validateTripPlan;
before(async () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ TripRouteResult: Result, hoursText, arrivalText } = await server.ssrLoadModule('/src/components/ai/TripRoutePanel.jsx'));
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

const KEY = 'AIzaTestOnlyEmbedKey_1234567890abcdefg';
const SAT_SPLIT = { state: 'INTERVALS', intervals: [{ start: '07:00', end: '11:30', nextDay: false }, { start: '13:30', end: '17:00', nextDay: false }] };
const UNKNOWN = { state: 'UNKNOWN', intervals: [] };
const week = { MONDAY: UNKNOWN, TUESDAY: UNKNOWN, WEDNESDAY: UNKNOWN, THURSDAY: UNKNOWN, FRIDAY: UNKNOWN, SATURDAY: SAT_SPLIT, SUNDAY: { state: 'CLOSED', intervals: [] } };
const timed = () => {
  const p = plan();
  p.departure = { date: '2026-12-19', time: '06:30' };
  p.candidates[0] = { ...p.candidates[0], hoursOnDate: SAT_SPLIT, weeklyHours: week, visitMinutes: 60,
    hoursEvidence: { url: 'https://example.test/hours', verifiedAt: '2026-11-01T00:00:00Z' },
    arrival: { date: '2026-12-19', time: '07:30', availability: 'OPEN', opensAt: null } };
  p.schedule = [{ locationId: 'p1', name: 'Đèo Hải Vân', arrival: { date: '2026-12-19', time: '07:30', availability: 'OPEN', opensAt: null }, visitMinutes: 60, leave: { date: '2026-12-19', time: '08:30' } }];
  p.destinationArrival = { date: '2026-12-19', time: '10:30' };
  p.scheduleNote = null;
  return p;
};
const render = (p, extra = {}) => renderToStaticMarkup(React.createElement(Result, { plan: p, selected: new Set(p.stopIds), busy: false, onToggle() {}, onRecalculate() {}, ...extra }));

test('departure time is optional and HH:mm when given, for a booking as well', () => {
  assert.deepEqual(tripRouteBody({ pickupBranchId: 'dn', returnBranchId: 'hn', date: '2026-12-19', departureTime: '06:30' }),
    { pickupBranchId: 'dn', returnBranchId: 'hn', date: '2026-12-19', departureTime: '06:30', stopIds: [] });
  assert.throws(() => tripRouteBody({ pickupBranchId: 'dn', returnBranchId: 'hn', date: '2026-12-19', departureTime: '6:30' }), /HH:mm/);
  assert.deepEqual(tripRouteBody({ bookingId: 'b1', departureTime: '06:30' }), { bookingId: 'b1', departureTime: '06:30', stopIds: [] }, 'a booking keeps a date only; the customer gives the time');
  assert.deepEqual(tripRouteBody({ bookingId: 'b1', departureTime: '' }), { bookingId: 'b1', stopIds: [] });
  assert.throws(() => tripRouteBody({ bookingId: 'b1', departureTime: '7h' }), /HH:mm/);
});

test('arrival, timetable and weekly hours with the weekend are shown; malformed times are refused', () => {
  assert.equal(validateTripPlan(timed()).status, 'VERIFIED');
  const html = render(timed());
  assert.match(html, /Khởi hành 06:30 ngày 19\/12\/2026 từ Đà Nẵng/);
  assert.match(html, /Nếu đi thẳng từ chi nhánh nhận: đến khoảng 07:30 — đang mở cửa/);
  assert.match(html, /Giờ mở cửa cả tuần/);
  assert.match(html, /Thứ 2: chưa xác minh/);
  assert.match(html, /<li class="font-semibold">Thứ 7 \(cuối tuần\): Mở 07:00–11:30, 13:30–17:00<\/li>/);
  assert.match(html, /<li class="font-semibold">Chủ nhật \(cuối tuần\): Đóng cửa<\/li>/);
  assert.match(html, /Nguồn: <a href="https:\/\/example\.test\/hours"[^>]*>https:\/\/example\.test\/hours<\/a> · kiểm chứng ngày 01\/11\/2026/);
  assert.match(html, /<strong>Đèo Hải Vân<\/strong>: đến khoảng 07:30 — đang mở cửa; tham quan ước tính 60 phút, rời đi khoảng 08:30/);
  assert.match(html, /Tới Huế khoảng 10:30\./);
  assert.match(html, /chưa tính chờ mở cửa, nghỉ hay giao thông/);
  assert.ok((html.match(/<label[\s\S]*?<\/label>/g) || []).every((label) => !/<details|<a /.test(label)), 'the week and its source link sit outside the checkbox label');
  assert.match(html, /<details/);
  const bad = timed(); bad.candidates[0].arrival = { date: '2026-12-19', time: '7:30', availability: 'OPEN', opensAt: null };
  assert.throws(() => validateTripPlan(bad), /Giờ đến/);
  const stray = timed(); stray.schedule[0].locationId = 'not-chosen';
  assert.throws(() => validateTripPlan(stray), /Lịch dự kiến/);
  const unverified = timed(); unverified.candidates[1].arrival = { date: '2026-12-19', time: '08:00', availability: 'UNKNOWN', opensAt: null };
  assert.throws(() => validateTripPlan(unverified), /Giờ đến/, 'no arrival time on a place without a verified route');
});

test('arrival wording covers opening later, closed, unknown and the next day', () => {
  assert.equal(arrivalText({ date: '2026-12-19', time: '12:00', availability: 'OPENS_LATER', opensAt: '13:30' }, '2026-12-19'), 'đến khoảng 12:00 — chưa mở, mở lúc 13:30');
  assert.equal(arrivalText({ date: '2026-12-19', time: '17:30', availability: 'CLOSED', opensAt: null }, '2026-12-19'), 'đến khoảng 17:30 — đã đóng cửa lúc đó');
  assert.equal(arrivalText({ date: '2026-12-20', time: '00:30', availability: 'UNKNOWN', opensAt: null }, '2026-12-19'), 'đến khoảng 00:30 ngày 20/12/2026 — chưa xác minh giờ mở cửa');
});

test('a special date on the trip day is pointed out next to the weekly hours', () => {
  const p = timed(); p.candidates[0].hoursOnDate = { state: 'CLOSED', intervals: [] };
  assert.match(render(p), /Ngày 19\/12\/2026 có lịch riêng: Đóng cửa ngày này\./);
  assert.doesNotMatch(render(timed()), /có lịch riêng/, 'no notice when the trip day follows the week');
});

test('the Google map is embedded only with a key, with the same ends and stops, and says Google routes on its own', () => {
  assert.doesNotMatch(render(timed()), /<iframe/, 'no key → no embedded map, the sketch and link stay');
  const html = render(timed(), { embedKey: KEY });
  assert.match(html, /<iframe title="Bản đồ Google của tuyến gợi ý" src="https:\/\/www\.google\.com\/maps\/embed\/v1\/directions\?key=AIzaTestOnlyEmbedKey_1234567890abcdefg&amp;origin=16\.0544000%2C108\.2022000&amp;destination=16\.4637000%2C107\.5909000&amp;mode=driving&amp;waypoints=16\.1572000%2C108\.0485000"/);
  assert.match(html, /referrerPolicy="no-referrer-when-downgrade"|referrerpolicy="no-referrer-when-downgrade"/);
  assert.match(html, /có thể khác tuyến ước tính ở trên/);
  assert.match(html, /Mở trên Google Maps/);
  const failed = { ...plan(), status: 'UNAVAILABLE', candidates: [], stopIds: [], path: [], distanceMeters: null, durationSeconds: null, googleMapsUrl: null };
  assert.doesNotMatch(render(failed, { embedKey: KEY }), /<iframe/);
});

test('more than three chosen stops warn that a phone browser link keeps only three', () => {
  const many = plan();
  many.candidates = ['p1', 'p2', 'p3', 'p4'].map((id, i) => ({ ...plan().candidates[0], locationId: id, latitude: 16.1 + i / 10 }));
  many.stopIds = ['p1', 'p2', 'p3', 'p4'];
  assert.match(render(many), /chỉ nhận tối đa 3 điểm ghé qua liên kết Google Maps; mở trên máy tính để xem đủ 4 điểm/);
  assert.doesNotMatch(render(plan()), /tối đa 3 điểm ghé/);
});

test('moments past midnight carry their date and visit times show without a departure', () => {
  const night = timed();
  night.departure = { date: '2026-12-19', time: '23:00' };
  night.schedule = [{ locationId: 'p1', name: 'Đèo Hải Vân', arrival: { date: '2026-12-19', time: '23:30', availability: 'OPEN', opensAt: null }, visitMinutes: 1440, leave: { date: '2026-12-20', time: '23:30' } }];
  night.destinationArrival = { date: '2026-12-21', time: '01:00' };
  const html = render(night);
  assert.match(html, /tham quan ước tính 1440 phút, rời đi khoảng 23:30 ngày 20\/12\/2026/);
  assert.match(html, /Tới Huế khoảng 01:00 ngày 21\/12\/2026\./);
  const straight = { ...timed(), stopIds: [], schedule: [], destinationArrival: { date: '2026-12-20', time: '00:30' } };
  straight.departure = { date: '2026-12-19', time: '23:30' };
  assert.match(render(straight), /đi thẳng tới Huế khoảng 00:30 ngày 20\/12\/2026/);
  const blocked = timed();
  blocked.schedule = [{ locationId: 'p1', name: 'Đèo Hải Vân', arrival: null, visitMinutes: 45, leave: null }];
  blocked.destinationArrival = null;
  assert.match(render(blocked), /<strong>Đèo Hải Vân<\/strong>: chưa tính được giờ đến; tham quan ước tính 45 phút<\/li>/, 'the visit time shows even without times');
  const cards = render({ ...plan(), stopIds: [] });
  assert.match(cards, /Đóng cửa ngày này — cân nhắc trước khi chọn · thời lượng tham quan chưa xác minh/);
  assert.match(render(timed()), /Mở 07:00–11:30, 13:30–17:00 · tham quan ước tính 60 phút/, 'a known visit time is on the card before any departure');
});
