import assert from "node:assert/strict";
import { test } from "node:test";
import { invoiceSummary } from "./invoiceSummary.js";
import { formatVietnamDate } from "./calendarDate.js";

// F-02 (P4-M4.5): the invoice page shows the stored total and the issue date.
test("reads the backend row: snake_case issue date and the stored total", () => {
  const row = { id: "i1", issued_at: 1795132800000, total: 1650000, items: [{ amount: 1500000 }, { amount: 100000 }] };
  assert.deepEqual(invoiceSummary(row), { issuedAt: 1795132800000, total: 1650000 });
  assert.equal(formatVietnamDate(invoiceSummary(row).issuedAt, { withTime: true }), "07:00 20/11/2026");
});

test("reads the demo invoice (issuedAt) and Spring's ISO text with an offset", () => {
  assert.deepEqual(invoiceSummary({ issuedAt: "2026-11-20T00:00:00Z", total: "900000" }), {
    issuedAt: "2026-11-20T00:00:00Z",
    total: 900000,
  });
  const spring = invoiceSummary({ issued_at: "2026-10-02T09:00:00.000+00:00", total: 100 });
  assert.equal(formatVietnamDate(spring.issuedAt, { withTime: true }), "16:00 02/10/2026");
});

test("never invents a total from the items and hides unreadable values", () => {
  assert.deepEqual(invoiceSummary({ items: [{ amount: 5 }] }), { issuedAt: null, total: null });
  assert.deepEqual(invoiceSummary({ total: "12,5", issued_at: "" }), { issuedAt: null, total: null });
  assert.deepEqual(invoiceSummary({ total: 1.5 }), { issuedAt: null, total: null });
  assert.deepEqual(invoiceSummary(null), { issuedAt: null, total: null });
});
