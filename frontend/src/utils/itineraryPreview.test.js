import assert from 'node:assert/strict';
import { test } from 'node:test';
import { candidateSetLines, explanationView, noPlanHint, planSourceLabel, previewExplanation, previewHeading, suggestionButtons } from './itineraryPreview.js';

test('each preview status has its own heading and only failures carry an explanation', () => {
  const headings = ['VALIDATED', 'NO_FEASIBLE_PLAN', 'NEEDS_DATA', 'UNAVAILABLE'].map(previewHeading);
  assert.equal(new Set(headings).size, 4);
  const set = { eligibleCount: 2, candidateIds: ['s', 'a'], excluded: [], truncatedLocationIds: [] };
  assert.equal(previewExplanation({ status: 'VALIDATED', planSource: 'BACKEND_SEARCH', candidateSet: set }), null);
  assert.match(previewExplanation({ status: 'NO_FEASIBLE_PLAN', planSource: 'BACKEND_SEARCH', candidateSet: set }), /Đã xét mọi thứ tự/);
  assert.match(previewExplanation({ status: 'NEEDS_DATA', planSource: null, candidateSet: set }), /không phải kết luận/);
  assert.match(previewExplanation({ status: 'UNAVAILABLE', planSource: null, candidateSet: null }), /chưa thể kết luận/);
  assert.equal(previewHeading('SOMETHING_ELSE'), 'KHÔNG XÁC ĐỊNH ĐƯỢC KẾT QUẢ');
  assert.equal(previewExplanation(null), null);
});

test('G6-R1: NO_FEASIBLE_PLAN claims an exhaustive search only when the backend searched the candidate set', () => {
  const set = { eligibleCount: 2, candidateIds: ['s', 'a'], excluded: [], truncatedLocationIds: [] };
  const earlyClosed = { status: 'NO_FEASIBLE_PLAN', planSource: null, candidateSet: null, notices: ['Điểm xuất phát đóng cửa'] };
  for (const early of [earlyClosed, { ...earlyClosed, planSource: 'BACKEND_SEARCH' }, { ...earlyClosed, candidateSet: set }]) {
    const text = previewExplanation(early);
    assert.doesNotMatch(text, /Đã xét mọi thứ tự/, JSON.stringify(early));
    assert.match(text, /dừng trước khi xét/);
    assert.match(text, /không phải kết luận đã thử mọi thứ tự/);
  }
  assert.match(previewExplanation({ status: 'NO_FEASIBLE_PLAN', planSource: 'BACKEND_SEARCH', candidateSet: set }), /Đã xét mọi thứ tự 2–4 điểm/);
});

test('plan source names the backend search and hides retired or unknown values', () => {
  assert.match(planSourceLabel('BACKEND_SEARCH'), /^Thứ tự do hệ thống tính: đã xét mọi thứ tự 2–4 điểm/);
  assert.doesNotMatch(planSourceLabel('BACKEND_SEARCH'), /AI|Qwen|Gemini/);
  assert.equal(planSourceLabel('QWEN'), null, 'G3: Qwen no longer chooses the order');
  assert.equal(planSourceLabel(null), null);
  assert.equal(planSourceLabel('GUESS'), null);
});

test('candidate set lines name the cap, truncated and excluded locations', () => {
  const names = { a: 'Bảo tàng', p6: 'Chợ', nometa: 'Điểm mới', shut: 'Đền' };
  const lines = candidateSetLines({
    eligibleCount: 10,
    candidateIds: ['s', 'a', 'p0', 'p1', 'p2', 'p3', 'p4', 'p5'],
    excluded: [{ locationId: 'nometa', reason: 'MISSING_METADATA' }, { locationId: 'shut', reason: 'NOT_OPEN_ON_DATE' }, { locationId: 'x', reason: 'NEW_REASON' }],
    truncatedLocationIds: ['p6', 'p7'],
  }, names);
  assert.equal(lines[0], 'Đã xét 8 địa điểm ứng viên đủ dữ liệu.');
  assert.match(lines[1], /chưa xét 2 điểm khác \(Chợ, p7\)/);
  assert.equal(lines[2], 'Không dùng Điểm mới: chưa có thông tin tham quan được kiểm chứng.');
  assert.equal(lines[3], 'Không dùng Đền: không mở cửa hoặc chưa rõ giờ mở cửa ngày này.');
  assert.equal(lines[4], 'Không dùng x: thiếu dữ liệu kiểm chứng.');
  assert.deepEqual(candidateSetLines(null, names), []);
  assert.deepEqual(candidateSetLines({ candidateIds: ['s', 'a'], excluded: [], truncatedLocationIds: [] }), ['Đã xét 2 địa điểm ứng viên đủ dữ liệu.']);
});

const ITEMS = [{ locationId: 'a', locationName: 'Bảo tàng' }, { locationId: 'b', locationName: 'Chùa' }];
const NOTES = [{ locationId: 'a', note: 'Đến lúc 08:00.' }, { locationId: 'b', note: 'Đến lúc 09:42.' }];

test('G5: the explanation label says the schedule is the system\'s and who wrote the wording', () => {
  const gemini = explanationView({ source: 'GEMINI', summary: ' Lịch trình 2 điểm. ', stops: NOTES, fallbackReason: null }, ITEMS);
  assert.equal(gemini.label, 'Lịch trình do hệ thống tính (OSRM); lời giải thích do Gemini viết và đã được kiểm tra khớp số liệu.');
  assert.equal(gemini.summary, 'Lịch trình 2 điểm.');
  assert.deepEqual(gemini.notes, [
    { locationId: 'a', name: 'Bảo tàng', note: 'Đến lúc 08:00.' },
    { locationId: 'b', name: 'Chùa', note: 'Đến lúc 09:42.' },
  ]);
  const reasons = {
    QUOTA: 'vì Gemini đã hết hạn mức.', DAILY_LIMIT: 'vì Gemini đã dùng hết lượt hôm nay.',
    OUTPUT_REJECTED: 'vì lời giải thích của Gemini không khớp số liệu lịch trình.', TIMEOUT: 'vì Gemini chưa phản hồi kịp.',
    NOT_CONFIGURED: 'vì Gemini chưa được bật.', CAPACITY: 'vì Gemini đang bận.',
  };
  for (const [reason, tail] of Object.entries(reasons)) {
    const view = explanationView({ source: 'TEMPLATE', summary: 'Mẫu.', stops: NOTES, fallbackReason: reason }, ITEMS);
    assert.equal(view.label, `Lịch trình do hệ thống tính (OSRM); đây là giải thích mẫu của hệ thống ${tail}`);
    assert.doesNotMatch(view.label, /Gemini viết/);
  }
  assert.equal(explanationView({ source: 'TEMPLATE', summary: 'Mẫu.', stops: NOTES, fallbackReason: 'NEW' }, ITEMS).label,
    'Lịch trình do hệ thống tính (OSRM); đây là giải thích mẫu của hệ thống.');
});

test('G5: notes are shown only when they follow the schedule exactly; unknown sources show nothing', () => {
  const base = { source: 'GEMINI', summary: 'Tóm tắt.', fallbackReason: null };
  for (const stops of [[...NOTES].reverse(), NOTES.slice(0, 1), [NOTES[0], { locationId: 'b', note: ' ' }], null]) {
    const view = explanationView({ ...base, stops }, ITEMS);
    assert.deepEqual(view.notes, [], JSON.stringify(stops));
    assert.equal(view.summary, 'Tóm tắt.');
  }
  assert.equal(explanationView({ ...base, summary: '', stops: [] }, ITEMS), null);
  assert.equal(explanationView({ ...base, source: 'QWEN', stops: NOTES }, ITEMS), null);
  assert.equal(explanationView(null, ITEMS), null);
  assert.equal(explanationView({ ...base, summary: 7, stops: NOTES }, ITEMS).summary, null);
});

test('RT-ITIN-NOPLAN: checked suggestions become buttons with the exact criteria to resend', () => {
  const set = { eligibleCount: 3, candidateIds: ['s', 'a', 'b'], excluded: [], truncatedLocationIds: [] };
  const result = {
    status: 'NO_FEASIBLE_PLAN', planSource: 'BACKEND_SEARCH', candidateSet: set,
    suggestions: [
      { kind: 'LATER_END', startTime: '08:00', endTime: '10:00', startLocationId: 's', startLocationName: 'Điểm s', locationCount: 2 },
      { kind: 'EARLIER_START', startTime: '06:30', endTime: '12:00', startLocationId: 's', startLocationName: 'Điểm s', locationCount: 3 },
      { kind: 'OTHER_START', startTime: '08:00', endTime: '12:00', startLocationId: 'a', startLocationName: '', locationCount: 2 },
      { kind: 'WIDER_DATE', startTime: '08:00', endTime: '12:00', startLocationId: 's' },
      { kind: 'LATER_END', startTime: '8:00', endTime: '24:00', startLocationId: 's' },
      { kind: 'OTHER_START', startTime: '08:00', endTime: '12:00', startLocationId: '' },
      null,
    ],
  };
  const buttons = suggestionButtons(result, { a: 'Chợ Hàn' });
  assert.deepEqual(buttons.map((b) => b.label), [
    'Kết thúc lúc 10:00 (hành trình 2 điểm)',
    'Bắt đầu lúc 06:30 (hành trình 3 điểm)',
    'Xuất phát từ Chợ Hàn (hành trình 2 điểm)',
  ], 'unknown kinds and malformed times or ids are dropped');
  assert.deepEqual(buttons[2].criteria, { startTime: '08:00', endTime: '12:00', startLocationId: 'a' });
  assert.equal(noPlanHint(result), null, 'buttons replace the generic hint');

  for (const status of ['VALIDATED', 'NEEDS_DATA', 'UNAVAILABLE']) {
    assert.deepEqual(suggestionButtons({ ...result, status }), [], `${status} never offers suggestions`);
  }
  assert.match(noPlanHint({ ...result, suggestions: [] }), /chưa tìm được khung giờ hoặc điểm xuất phát khác đã kiểm tuyến/);
  assert.match(noPlanHint({ status: 'NO_FEASIBLE_PLAN', planSource: null, candidateSet: null }), /nới rộng khung giờ/,
    'an early stop keeps the general hint: no alternatives were checked');
});

test('P2-BRANCH: branch legs and journey totals are shown, and nothing without a branch', async () => {
  const { branchJourneyView, branchFields } = await import('./itineraryPreview.js');
  assert.equal(branchJourneyView(null), null);
  assert.equal(branchJourneyView({ outbound: null }), null);
  const out = { branchId: 'dn', branchName: 'Đà Nẵng', travelMinutes: 15, distanceKm: 2 };
  const oneWay = branchJourneyView({ outbound: out, inbound: null, totalTravelMinutes: 35, totalDistanceKm: 4, finishTime: '10:05' });
  assert.deepEqual(oneWay.lines, ['Từ chi nhánh đến điểm đầu: Đà Nẵng · ~15 phút · 2.0 km']);
  assert.equal(oneWay.totalTravelMinutes, 35);
  assert.equal(oneWay.totalDistanceKm, '4.0');
  const round = branchJourneyView({ outbound: out, inbound: { ...out, travelMinutes: 20, distanceKm: 3.04 },
    totalTravelMinutes: 55, totalDistanceKm: 7.04, finishTime: '10:25' });
  assert.equal(round.lines.length, 2);
  assert.match(round.lines[1], /^Từ điểm cuối về chi nhánh: Đà Nẵng · ~20 phút · 3\.0 km$/);
  assert.equal(round.finishTime, '10:25');
  assert.deepEqual(branchFields('', true), { startBranchId: null, returnToBranch: false }, 'returning needs a branch');
  assert.deepEqual(branchFields('dn', false), { startBranchId: 'dn', returnToBranch: false });
  assert.deepEqual(branchFields('dn', 'yes'), { startBranchId: 'dn', returnToBranch: true });
});
