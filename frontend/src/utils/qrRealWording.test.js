import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { URL } from "node:url";

// RT-QRREAL (owner decision 03/12/2026): the QR deposit, refund, remaining-rent and return-settlement screens treat the
// QR transfer as a real payment channel. Internal names (DEMO_QR_MANUAL, the `demo` API flag) are not shown and stay.
const SCREENS = [
  "../components/user/BookingDeposit.jsx",
  "../components/user/QrReceiptForm.jsx",
  "../pages/api/ApiPaymentsPage.jsx",
  "../pages/api/ApiScreens.jsx",
  "./qrReceipt.js",
  "./qrReconciliation.js",
  "../components/booking/PaymentSchedule.jsx",
  "../components/booking/RentalBalance.jsx",
  "../components/booking/ReturnSettlement.jsx",
];
const DEMO_WORDING = /QR DEMO|khoản DEMO|hoàn DEMO|cọc DEMO|là DEMO|trong DEMO|ghi nhận DEMO|giả lập|Mô phỏng|chuyển tiền thật|thu tiền thật/;

test("RT-QRREAL: no demo or simulation wording is left on the QR payment screens", () => {
  for (const file of SCREENS) {
    const lines = readFileSync(new URL(file, import.meta.url), "utf8").split(/\r?\n/);
    const hits = lines.map((line, i) => [i + 1, line]).filter(([, line]) => DEMO_WORDING.test(line)).map(([n]) => n);
    assert.deepEqual(hits, [], `${file} lines ${hits.join(", ")}`);
  }
});

test("RT-QRREAL: the wording check catches each form the screens used before", () => {
  for (const old of ["Mã QR DEMO — không chuyển tiền thật", "Ghi nhận cọc QR DEMO", "Đã ghi nhận khoản DEMO 1 ₫",
    "Xác nhận đã hoàn DEMO", "Tài khoản nguồn (giả lập)", "Mô phỏng — Không chuyển tiền thật", "Bản thử nghiệm: không thu tiền thật."]) {
    assert.match(old, DEMO_WORDING, old);
  }
  for (const kept of ["Chuyển khoản QR", "VNPAY Sandbox", "DEMO_QR_MANUAL", "Ảnh minh họa"]) assert.doesNotMatch(kept, DEMO_WORDING, kept);
});
