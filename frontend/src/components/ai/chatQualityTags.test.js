import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath, URL } from 'node:url';
import { createServer } from 'vite';

// P8: the approved quality tags ride along in the chat criteria and show as a reason on the car card.
let server, validCriteria, QUALITY_TAGS, qualityMatches, cardReasons;
before(async () => {
  const root = fileURLToPath(new URL('../../..', import.meta.url));
  server = await createServer({ root, configFile: `${root}/vite.config.js`, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true }, server: { middlewareMode: true } });
  ({ validCriteria, QUALITY_TAGS } = await server.ssrLoadModule('/src/api/assistantChat.js'));
  ({ qualityMatches, cardReasons } = await server.ssrLoadModule('/src/components/ai/AssistantChat.jsx'));
});
after(async () => { await server?.close(); });

const card = reasonCodes => ({ vehicleId: 'v1', vehicleName: 'Toyota Vios', seats: 5, transmission: 'AUTO', rentalDays: 4,
  rentalTotal: 2_600_000, oneWayFee: 0, total: 2_600_000, reasonCodes });

test('the approved tags are exactly the three the owner chose', () => {
  assert.deepEqual(QUALITY_TAGS, ['Tiết kiệm nhiên liệu', 'Ghế êm, rộng', 'Cốp rộng']);
});

test('criteria carry approved quality tags only, without repeats', () => {
  assert.equal(validCriteria({ pickupDate: '2026-10-22', qualityTags: ['Tiết kiệm nhiên liệu', 'Cốp rộng'] }), true);
  assert.equal(validCriteria({ pickupDate: '2026-10-22' }), true, 'the field may be left out');
  for (const qualityTags of [['Chạy êm'], ['Cốp rộng', 'Cốp rộng'], [], 'Cốp rộng', [1]])
    assert.equal(validCriteria({ pickupDate: '2026-10-22', qualityTags }), false, JSON.stringify(qualityTags));
});

test('a car carrying a wished tag shows it as a reason; other codes and unknown tags do not', () => {
  const tagged = card(['WITHIN_TOTAL_BUDGET', 'QUALITY_MATCH:Tiết kiệm nhiên liệu', 'QUALITY_MATCH:Ghế êm, rộng', 'QUALITY_MATCH:Lừa đảo']);
  assert.deepEqual(qualityMatches(tagged), ['Tiết kiệm nhiên liệu', 'Ghế êm, rộng']);
  assert.equal(cardReasons(tagged, {}), 'Trong tổng ngân sách · Có: Tiết kiệm nhiên liệu, Ghế êm, rộng');
  const plain = card(['WITHIN_TOTAL_BUDGET']);
  assert.deepEqual(qualityMatches(plain), []);
  assert.equal(cardReasons(plain, {}), 'Trong tổng ngân sách');
});
