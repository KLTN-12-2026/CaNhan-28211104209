import assert from "node:assert/strict";
import { after, afterEach, before, beforeEach, test } from "node:test";
import { fileURLToPath, URL } from "node:url";
import process from "node:process";
import { act, createElement } from "react";
import { AxiosError } from "axios";
import { JSDOM } from "jsdom";
import { createServer } from "vite";

const frontendRoot = fileURLToPath(new URL("../..", import.meta.url));
const originalGlobals = new Map();
const roots = new Set();
const requests = [];
let dom;
let viteServer;
let apiClient;
let AuthProvider;
let ApiBookingDetailPage;
let ApiProfilePage;
let MemoryRouter;
let Routes;
let Route;
let createRoot;
let originalAdapter;

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}

function response(request, data, status = 200) {
  request.resolve({ config: request.config, data, headers: {}, status, statusText: "OK" });
}

function take(url, method) {
  const request = requests.find(
    (candidate) => !candidate.claimed && candidate.config.url === url &&
      (candidate.config.method || "get").toLowerCase() === method,
  );
  assert.ok(request, `expected ${method.toUpperCase()} ${url}`);
  request.claimed = true;
  return request;
}

function setValue(element, value) {
  const prototype = element instanceof dom.window.HTMLTextAreaElement
    ? dom.window.HTMLTextAreaElement.prototype
    : element instanceof dom.window.HTMLSelectElement
      ? dom.window.HTMLSelectElement.prototype
      : dom.window.HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, "value").set.call(element, value);
  element.dispatchEvent(new dom.window.Event("input", { bubbles: true }));
  element.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
}

async function mount(area = "user") {
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  await act(async () => root.render(createElement(
    AuthProvider,
    null,
    createElement(MemoryRouter, { initialEntries: [`/${area}/bookings/c7-report-ui`] },
      createElement(Routes, null, createElement(Route, {
        path: "/:area/bookings/:bookingId",
        element: createElement(ApiBookingDetailPage, { area }),
      })),
    ),
  )));
  return { container, root };
}

before(async () => {
  process.env.VITE_DATA_MODE = "api";
  dom = new JSDOM("<!doctype html><html><body></body></html>", { url: "http://localhost/" });
  for (const [name, value] of Object.entries({
    window: dom.window,
    document: dom.window.document,
    navigator: dom.window.navigator,
    localStorage: dom.window.localStorage,
    sessionStorage: dom.window.sessionStorage,
    HTMLElement: dom.window.HTMLElement,
    MutationObserver: dom.window.MutationObserver,
    Node: dom.window.Node,
    Event: dom.window.Event,
    FormData: dom.window.FormData,
    IS_REACT_ACT_ENVIRONMENT: true,
  })) {
    originalGlobals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, writable: true, value });
  }
  ({ createRoot } = await import("react-dom/client"));
  viteServer = await createServer({
    configFile: `${frontendRoot}/vite.config.js`,
    root: frontendRoot,
    appType: "custom",
    logLevel: "error",
    optimizeDeps: { noDiscovery: true },
    server: { middlewareMode: true },
  });
  ({ AuthProvider } = await viteServer.ssrLoadModule("/src/context/AuthContext.jsx"));
  ({ ApiBookingDetailPage, ApiProfilePage } = await viteServer.ssrLoadModule("/src/pages/api/ApiScreens.jsx"));
  ({ default: apiClient } = await viteServer.ssrLoadModule("/src/api/client.js"));
  ({ MemoryRouter, Routes, Route } = await viteServer.ssrLoadModule("react-router-dom"));
  originalAdapter = apiClient.defaults.adapter;
});

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  requests.length = 0;
  apiClient.defaults.adapter = (config) => {
    if (config.url === "/bookings/c7-report-ui/review") {
      return Promise.resolve({ config, data: null, headers: {}, status: 200, statusText: "OK" });
    }
    const request = { ...deferred(), config, claimed: false };
    requests.push(request);
    return request.promise;
  };
});

afterEach(async () => {
  for (const root of roots) {
    await act(async () => root.unmount());
  }
  roots.clear();
  document.body.replaceChildren();
  apiClient.defaults.adapter = originalAdapter;
});

after(async () => {
  await viteServer?.close();
  for (const [name, descriptor] of originalGlobals) {
    if (descriptor) Object.defineProperty(globalThis, name, descriptor);
    else delete globalThis[name];
  }
});

test("mounted incident report locks duplicate submit, maps Vietnam time, and reads the created case back", async () => {
  const { container } = await mount();
  const bookingRequest = take("/bookings/c7-report-ui", "get");
  await act(async () => response(bookingRequest, {
    booking: { id: "c7-report-ui", status: "COMPLETED", version: 0 },
    records: [
      { kind: "HANDOVER", occurred_at: "2026-10-10T02:00:00Z" },
      { kind: "RETURN", occurred_at: "2026-10-10T04:00:00Z" },
    ],
  }));
  const listRequest = take("/incidents?bookingId=c7-report-ui", "get");
  assert.ok(container.querySelector(".animate-pulse"), "incident list remains in loading state while GET is held");
  listRequest.reject(new AxiosError("Request failed with status code 500", "ERR_BAD_RESPONSE", listRequest.config, undefined, {
    config: listRequest.config, data: { message: "Lỗi tải danh sách sự cố." }, headers: {}, status: 500, statusText: "Server Error",
  }));
  await act(async () => {});
  assert.match(container.textContent, /Lỗi tải danh sách sự cố/);
  assert.doesNotMatch(container.textContent, /Chưa có hồ sơ sự cố/);
  const retryButton = [...container.querySelectorAll("button")].find((button) => button.textContent.includes("Thử tải lại"));
  assert.ok(retryButton, "failed list request exposes retry");
  await act(async () => retryButton.dispatchEvent(new dom.window.MouseEvent("click", { bubbles: true })));
  const retryListRequest = take("/incidents?bookingId=c7-report-ui", "get");
  assert.ok(container.querySelector(".animate-pulse"), "retry returns list to loading state");
  await act(async () => response(retryListRequest, []));

  const form = [...container.querySelectorAll("form")].find((item) =>
    item.querySelector('[name="occurredAt"]'),
  );
  assert.ok(form, "completed booking should expose report form");
  const occurredAt = form.querySelector('[name="occurredAt"]');
  assert.equal(occurredAt.min, "2026-10-10T09:00");
  assert.equal(occurredAt.max, "2026-10-10T11:00");
  assert.equal(occurredAt.value, "2026-10-10T11:00");
  assert.equal(occurredAt.required, true);
  assert.equal(form.querySelector('[name="description"]').required, true);
  assert.equal(form.checkValidity(), false, "missing report description is invalid in the mounted form");
  assert.equal(form.querySelector('[name="blockVehicle"]'), null, "USER has no vehicle-control checkbox");
  setValue(form.querySelector('[name="description"]'), "Vết xước phát hiện khi trả xe");
  assert.equal(form.checkValidity(), true);

  await act(async () => {
    form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true }));
  });
  const post = take("/incidents", "post");
  const payload = typeof post.config.data === "string" ? JSON.parse(post.config.data) : post.config.data;
  assert.equal(payload.occurredAt, "2026-10-10T04:00:00.000Z");
  assert.equal(payload.bookingId, "c7-report-ui");
  assert.equal(payload.blockVehicle, false);

  await act(async () => {
    form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true }));
  });
  assert.equal(requests.filter((item) => item.config.url === "/incidents" && item.config.method === "post").length, 1);
  assert.equal(form.querySelector("button").disabled, true);

  await act(async () => response(post, {
    id: "case-c7-ui-1",
    bookingId: "c7-report-ui",
    kind: "DAMAGE",
    occurredAt: payload.occurredAt,
    reportedAt: "2026-10-11T04:00:00Z",
    description: payload.description,
    status: "OPEN",
    version: 0,
  }, 201));
  const reloadedList = take("/incidents?bookingId=c7-report-ui", "get");
  await act(async () => response(reloadedList, [{
    id: "case-c7-ui-1", kind: "DAMAGE", status: "OPEN",
    occurredAt: "2026-10-10T04:00:00Z", reportedAt: "2026-10-11T04:00:00Z",
    description: "Vết xước phát hiện khi trả xe", version: 0,
  }]));
  assert.match(container.textContent, /Hư hỏng · Đã tiếp nhận/);
  assert.match(container.textContent, /Chưa có kết luận trách nhiệm hoặc khấu trừ/);
  assert.doesNotMatch(container.textContent, /Đã thanh toán|Đã khấu trừ/);

  const historyButton = [...container.querySelectorAll("button")].find((button) => button.textContent.includes("Lịch sử"));
  await act(async () => historyButton.dispatchEvent(new dom.window.MouseEvent("click", { bubbles: true })));
  const eventsRequest = take("/incidents/case-c7-ui-1/events", "get");
  assert.match(container.textContent, /Đang tải lịch sử hồ sơ/);
  eventsRequest.reject(new AxiosError("Request failed with status code 500", "ERR_BAD_RESPONSE", eventsRequest.config, undefined, {
    config: eventsRequest.config, data: { message: "Lỗi tải lịch sử." }, headers: {}, status: 500, statusText: "Server Error",
  }));
  await act(async () => {});
  assert.match(container.textContent, /Lỗi tải lịch sử/);
  assert.doesNotMatch(container.textContent, /HANDOVER → OPEN/);
  const historyRetry = [...container.querySelectorAll("button")].find((button) => button.textContent.includes("Thử tải lại lịch sử"));
  assert.ok(historyRetry);
  await act(async () => historyRetry.dispatchEvent(new dom.window.MouseEvent("click", { bubbles: true })));
  const retriedEvents = take("/incidents/case-c7-ui-1/events", "get");
  await act(async () => response(retriedEvents, [{
    action: "OPEN", occurred_at: "2026-10-11T04:00:00Z", next_status: "OPEN",
    note: "Tiếp nhận hồ sơ; chưa có kết luận trách nhiệm.",
  }]));
  assert.match(container.textContent, /Tiếp nhận hồ sơ; chưa có kết luận trách nhiệm/);

  await act(async () => historyButton.dispatchEvent(new dom.window.MouseEvent("click", { bubbles: true })));
  const refreshEvents = take("/incidents/case-c7-ui-1/events", "get");
  assert.match(container.textContent, /Đang tải lịch sử hồ sơ/);
  assert.doesNotMatch(container.textContent, /Tiếp nhận hồ sơ; chưa có kết luận trách nhiệm/);
  await act(async () => response(refreshEvents, [{
    action: "OPEN", occurred_at: "2026-10-11T04:00:00Z", next_status: "OPEN",
    note: "Lịch sử mới đọc lại từ API.",
  }]));
  assert.match(container.textContent, /Lịch sử mới đọc lại từ API/);
});

test("mounted incident report displays API authorization errors without a success claim or list reload", async () => {
  const { container } = await mount();
  await act(async () => response(take("/bookings/c7-report-ui", "get"), {
    booking: { id: "c7-report-ui", status: "IN_PROGRESS", version: 0 },
    records: [{ kind: "HANDOVER", occurred_at: "2026-10-10T02:00:00Z" }],
  }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), []));
  const form = [...container.querySelectorAll("form")].find((item) => item.querySelector('[name="occurredAt"]'));
  assert.ok(form);
  setValue(form.querySelector('[name="description"]'), "Báo sự cố thử");
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const post = take("/incidents", "post");
  const responseBody = { message: "Không có quyền truy cập hồ sơ này." };
  post.reject(new AxiosError("Request failed with status code 403", "ERR_BAD_REQUEST", post.config, undefined, {
    config: post.config, data: responseBody, headers: {}, status: 403, statusText: "Forbidden",
  }));
  await act(async () => {});
  assert.match(container.textContent, /Không có quyền truy cập hồ sơ này/);
  assert.doesNotMatch(container.textContent, /Đã lập hồ sơ sự cố/);
  assert.equal(requests.filter((item) => item.config.url === "/incidents?bookingId=c7-report-ui" && item.config.method === "get").length, 1);
});

test("mounted incident assessment permits one pending POST and releases its guard after a conflict", async () => {
  const { container } = await mount("staff");
  await act(async () => response(take("/bookings/c7-report-ui", "get"), {
    booking: { id: "c7-report-ui", status: "COMPLETED", version: 0 },
    records: [{ kind: "HANDOVER", occurred_at: "2026-10-10T02:00:00Z" }],
  }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [{
    id: "assessment-case", kind: "DAMAGE", status: "OPEN", description: "Assessment fixture", version: 0,
  }]));
  const form = [...container.querySelectorAll("form")].find((item) => item.querySelector('[name="assessedDamage"]'));
  assert.ok(form);
  for (const [name, value] of Object.entries({ assessedDamage: "1000000", thirdPartyCoverage: "250000", requestedAmount: "750000", responsibilityBasis: "Verified evidence", note: "Assessment" })) {
    setValue(form.querySelector(`[name="${name}"]`), value);
  }
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const pending = take("/incidents/assessment-case/actions", "post");
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  assert.equal(requests.filter((r) => r.config.url === "/incidents/assessment-case/actions").length, 1);
  assert.equal(form.querySelector("button").disabled, true);
  pending.reject(new AxiosError("Conflict", "ERR_BAD_REQUEST", pending.config, undefined, {
    config: pending.config, data: { message: "Hồ sơ đã thay đổi." }, headers: {}, status: 409, statusText: "Conflict",
  }));
  await act(async () => {});
  assert.match(container.textContent, /Hồ sơ đã thay đổi/);
  assert.doesNotMatch(container.textContent, /Đã cập nhật hồ sơ/);
  assert.equal(form.querySelector("button").disabled, false);
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const retry = take("/incidents/assessment-case/actions", "post");
  assert.equal(requests.filter((r) => r.config.url === "/incidents/assessment-case/actions").length, 2);
  await act(async () => response(retry, { status: "ASSESSED", version: 1 }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [{
    id: "assessment-case", kind: "DAMAGE", status: "ASSESSED", description: "Assessment fixture", version: 1,
  }]));
  assert.match(container.textContent, /Hư hỏng · Đã đánh giá/);
});

const fineFixture = { noticeNumber: "BB-123", issuingAuthority: "Cơ quan thử nghiệm", violationAct: "Vượt đèn đỏ", fineAmount: 1500000, fineDueDate: "2026-12-05", paymentStatus: "UNPAID", emailSentAt: null };
async function mountFine(area) {
  const result = await mount(area);
  await act(async () => response(take("/bookings/c7-report-ui", "get"), {
    booking: { id: "c7-report-ui", status: "COMPLETED", version: 0 }, records: [{ kind: "HANDOVER", occurred_at: "2026-10-10T02:00:00Z" }],
  }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [{
    id: "fine-case", bookingId: "c7-report-ui", kind: "VIOLATION", status: "OPEN", description: "Vi phạm", version: 2, fine: fineFixture,
  }]));
  return result;
}
test("staff violation form submits all fine fields, hides company payment and prevents duplicate payment", async () => {
  const { container } = await mountFine("staff");
  assert.equal(container.querySelector('option[value="COMPANY_PAID"]'), null);
  assert.equal(container.querySelector('[name="assessedDamage"]'), null);
  const kind = container.querySelector('[name="kind"]');
  await act(async () => setValue(kind, "VIOLATION"));
  const form = kind.closest("form");
  for (const [name,value] of Object.entries({ noticeNumber: "BB-124", issuingAuthority: "Cơ quan", violationAct: "Vượt đèn đỏ", fineAmount: "1500000", fineDueDate: "2026-12-05", description: "Địa điểm vi phạm" })) {
    assert.ok(form.querySelector(`[name="${name}"]`).required);
    setValue(form.querySelector(`[name="${name}"]`), value);
  }
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  assert.deepEqual(JSON.parse(take("/incidents", "post").config.data).fine, {
    noticeNumber: "BB-124", issuingAuthority: "Cơ quan", violationAct: "Vượt đèn đỏ", fineAmount: "1500000", fineDueDate: "2026-12-05",
  });
  const payment = container.querySelector('[name="evidence"]').closest("form");
  setValue(payment.querySelector('[name="evidence"]'), "Biên lai khách");
  await act(async () => {
    payment.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true }));
    payment.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true }));
  });
  assert.equal(requests.filter(r => r.config.url === "/incidents/fine-case/fine-payment").length,1);
  assert.deepEqual(JSON.parse(take("/incidents/fine-case/fine-payment", "post").config.data), { version: 2, next: "CUSTOMER_PAID", evidence: "Biên lai khách" });
});
test("user cannot see fine inputs or management actions", async () => {
  const { container } = await mountFine("user");
  await act(async () => setValue(container.querySelector('[name="kind"]'), "VIOLATION"));
  assert.equal(container.querySelector('[name="noticeNumber"]'),null);
  assert.equal(container.querySelector('[name="evidence"]'),null);
  assert.doesNotMatch(container.textContent,/Gửi lại thông báo/);
  assert.match(container.textContent,/BB-123/);
});
test("admin company payment preserves API conflict and email retry reloads state", async () => {
  const { container } = await mountFine("admin");
  const payment = container.querySelector('[name="evidence"]').closest("form");
  setValue(payment.querySelector('[name="next"]'),"COMPANY_PAID");
  setValue(payment.querySelector('[name="evidence"]'),"Biên lai công ty");
  await act(async () => payment.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const post = take("/incidents/fine-case/fine-payment","post");
  assert.equal(JSON.parse(post.config.data).next,"COMPANY_PAID");
  await act(async () => post.reject(new AxiosError("Conflict","ERR_BAD_REQUEST",post.config,undefined,{ config:post.config, data:{message:"Chỉ nộp thay sau hạn nộp."}, status:409, headers:{} })));
  assert.match(container.textContent,/Chỉ nộp thay sau hạn nộp/);
  assert.doesNotMatch(container.textContent,/Đã ghi nhận nộp phạt/);
  const resend = [...container.querySelectorAll("button")].find(b => b.textContent === "Gửi lại thông báo");
  await act(async () => resend.click());
  const retry = take("/incidents/fine-case/resend-notice","post");
  assert.deepEqual(JSON.parse(retry.config.data),{version:2});
  await act(async () => response(retry,{}));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui","get"),[{ id:"fine-case",kind:"VIOLATION",status:"OPEN",version:3,fine:{...fineFixture,emailSentAt:"2026-12-01T01:00:00Z"} }]));
  assert.match(container.textContent,/Email đã gửi/);
  assert.equal([...container.querySelectorAll("button")].find(b=>b.textContent === "Gửi lại thông báo"),undefined);
});
test("profile shows loading, error retry, owned notice details and empty state from API", async () => {
  const container=document.createElement("div");document.body.append(container);const root=createRoot(container);roots.add(root);
  await act(async () => root.render(createElement(AuthProvider,null,createElement(MemoryRouter,null,createElement(ApiProfilePage)))));
  assert.match(container.textContent,/Đang tải thông báo/);
  const initial=take("/incidents/my-violations","get");
  await act(async () => initial.reject(new AxiosError("Failure","ERR_BAD_RESPONSE",initial.config,undefined,{config:initial.config,data:{message:"Không tải được thông báo"},status:500,headers:{}})));
  assert.match(container.textContent,/Không tải được thông báo/);
  assert.doesNotMatch(container.textContent,/Chưa có thông báo vi phạm/);
  await act(async () => [...container.querySelectorAll("button")].find(b=>b.textContent === "Thử tải lại thông báo").click());
  await act(async () => response(take("/incidents/my-violations","get"),[{vehicleId:"v1",vehicleName:"Xe của chuyến thuê",incident:{id:"n1",bookingId:"b1",occurredAt:"2026-10-10T03:00:00Z",description:"Tại ngã tư",fine:fineFixture}}]));
  for (const text of ["Xe của chuyến thuê","Tại ngã tư","BB-123","Cơ quan thử nghiệm","Vượt đèn đỏ","Chưa nộp"]) assert.ok(container.textContent.includes(text));
  assert.ok(container.querySelector('a[href="/user/bookings/b1"]'));
  assert.equal(container.querySelector('[name="evidence"]'),null);
  await act(async () => root.unmount());roots.delete(root);
  const emptyRoot=createRoot(container);roots.add(emptyRoot);
  await act(async () => emptyRoot.render(createElement(AuthProvider,null,createElement(MemoryRouter,null,createElement(ApiProfilePage)))));
  await act(async () => response(take("/incidents/my-violations","get"),[]));
  assert.match(container.textContent,/Chưa có thông báo vi phạm/);
});

const claimFixture = { id: "claim-case", bookingId: "c7-report-ui", kind: "DAMAGE", status: "CLAIMED", description: "Hư hại", requestedAmount: 1500000, responsibilityBasis: "Biên bản TS4", version: 4, claim: { dueDate: "2026-10-16", paymentStatus: null, emailSentAt: null } };
async function mountClaim(area, incident = claimFixture) {
  const result = await mount(area);
  await act(async () => response(take("/bookings/c7-report-ui", "get"), { booking: { id: "c7-report-ui", status: "RETURNED", version: 0 }, records: [] }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [incident]));
  return result;
}
test("staff records full compensation with evidence and version, locks duplicate and retains API failure", async () => {
  const { container } = await mountClaim("staff");
  assert.equal(container.querySelector('option[value="WAIVED"]'), null);
  const form = container.querySelector('form[aria-label="Xử lý bồi thường"]');
  assert.ok(form.querySelector('[name="evidence"]').required);
  setValue(form.querySelector('[name="evidence"]'), "Biên lai TS4");
  await act(async () => { form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })); form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })); });
  const post = take("/incidents/claim-case/claim-payment", "post");
  assert.deepEqual(JSON.parse(post.config.data), { version: 4, next: "CUSTOMER_PAID", amount: 1500000, evidence: "Biên lai TS4" });
  assert.equal(requests.filter(r => r.config.url === "/incidents/claim-case/claim-payment").length, 1);
  await act(async () => post.reject(new AxiosError("Conflict", "ERR_BAD_REQUEST", post.config, undefined, { config: post.config, data: { message: "Hồ sơ đã thay đổi." }, status: 409, headers: {} })));
  assert.match(container.textContent, /Hồ sơ đã thay đổi/);
  assert.doesNotMatch(container.textContent, /Đã ghi nhận xử lý/);
  assert.equal(form.querySelector("button").disabled, false);
});
test("admin can waive with reason and reads settled claim back", async () => {
  const { container } = await mountClaim("admin");
  const form = container.querySelector('form[aria-label="Xử lý bồi thường"]');
  setValue(form.querySelector('[name="next"]'), "WAIVED");setValue(form.querySelector('[name="evidence"]'), "Lý do miễn TS4");
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const post = take("/incidents/claim-case/claim-payment", "post");assert.equal(JSON.parse(post.config.data).next, "WAIVED");
  assert.equal(JSON.parse(post.config.data).evidence, "Lý do miễn TS4");
  await act(async () => response(post, {}));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [{ ...claimFixture, version: 5, claim: { ...claimFixture.claim, paymentStatus: "WAIVED", paymentEvidence: "Lý do miễn TS4" } }]));
  assert.match(container.textContent, /Đã miễn/);assert.match(container.textContent, /Lý do miễn TS4/);
  assert.equal(container.querySelector('form[aria-label="Xử lý bồi thường"]'), null);
});
test("admin claim form requires and sends due date, user has no settlement controls", async () => {
  const { container } = await mountClaim("admin", { ...claimFixture, status: "ASSESSED", claim: {} });
  const due = container.querySelector('[name="claimDueDate"]');assert.ok(due.required);setValue(due, "2026-12-05");
  const form = due.closest("form");setValue(form.querySelector('[name="note"]'), "Gửi yêu cầu");
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const payload = JSON.parse(take("/incidents/claim-case/actions", "post").config.data);
  assert.equal(payload.claimDueDate, "2026-12-05");assert.equal(payload.next, "CLAIMED");assert.equal(payload.version, 4);
  const user = await mountClaim("user");assert.equal(user.container.querySelector('form[aria-label="Xử lý bồi thường"]'), null);assert.doesNotMatch(user.container.textContent, /Gửi lại yêu cầu bồi thường/);
});
test("claim resend checks response state without asserting delivery before readback", async () => {
  const { container } = await mountClaim("staff");
  await act(async () => [...container.querySelectorAll("button")].find(b => b.textContent === "Gửi lại yêu cầu bồi thường").click());
  const retry = take("/incidents/claim-case/resend-claim", "post");assert.deepEqual(JSON.parse(retry.config.data), { version: 4 });
  await act(async () => response(retry, {}));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), [{ ...claimFixture, version: 5, claim: { ...claimFixture.claim, emailSentAt: "2026-12-01T01:00:00Z" } }]));
  assert.match(container.textContent, /Email bồi thường đã gửi/);assert.equal([...container.querySelectorAll("button")].find(b => b.textContent === "Gửi lại yêu cầu bồi thường"), undefined);
});
test("profile claims show API error, debt amount, basis, deadline and owned booking link", async () => {
  const container = document.createElement("div");document.body.append(container);const root = createRoot(container);roots.add(root);
  await act(async () => root.render(createElement(AuthProvider, null, createElement(MemoryRouter, null, createElement(ApiProfilePage)))));
  assert.match(container.textContent, /Đang tải yêu cầu bồi thường/);
  const initial = take("/incidents/my-claims", "get");
  await act(async () => initial.reject(new AxiosError("Failure", "ERR_BAD_RESPONSE", initial.config, undefined, { config: initial.config, data: { message: "Không tải được bồi thường" }, status: 500, headers: {} })));
  assert.match(container.textContent, /Không tải được bồi thường/);assert.doesNotMatch(container.textContent, /Chưa có yêu cầu bồi thường/);
  await act(async () => [...container.querySelectorAll("button")].find(b => b.textContent === "Thử tải lại bồi thường").click());
  await act(async () => response(take("/incidents/my-claims", "get"), { claims: [{ incident: claimFixture, vehicleName: "Xe TS4" }], debt: { count: 1, total: 1500000 } }));
  for (const text of ["Tài khoản có công nợ", "1 khoản quá hạn", "1.500.000", "Biên bản TS4", "Hạn trả", "Chưa trả", "Xe TS4"]) assert.ok(container.textContent.includes(text), text);
  assert.ok(container.querySelector('a[href="/user/bookings/c7-report-ui"]'));assert.equal(container.querySelector('[name="evidence"]'), null);
  await act(async () => root.unmount());roots.delete(root);
  const next = createRoot(container);roots.add(next);await act(async () => next.render(createElement(AuthProvider, null, createElement(MemoryRouter, null, createElement(ApiProfilePage)))));
  await act(async () => response(take("/incidents/my-claims", "get"), { claims: [], debt: { count: 0, total: 0 } }));
  assert.match(container.textContent, /Chưa có yêu cầu bồi thường/);assert.doesNotMatch(container.textContent, /Tài khoản có công nợ/);
});

// NV5 (21/12/2026): an incident that blocks the car locks it at once; the trips it can no longer serve are shown after.
test("staff incident that blocks the car shows the affected bookings after saving; without blocking nothing is read", async () => {
  const { container } = await mount("staff");
  await act(async () => response(take("/bookings/c7-report-ui", "get"), {
    booking: { id: "c7-report-ui", status: "IN_PROGRESS", version: 0, vehicleId: "car-9", vehicleName: "Xe sự cố" },
    records: [{ kind: "HANDOVER", occurred_at: "2026-10-10T02:00:00Z" }],
  }));
  await act(async () => response(take("/incidents?bookingId=c7-report-ui", "get"), []));
  const form = container.querySelector('[name="kind"]').closest("form");
  setValue(form.querySelector('[name="description"]'), "Va quẹt");
  form.querySelector('[name="blockVehicle"]').checked = true;
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const post = take("/incidents", "post");
  assert.equal(JSON.parse(post.config.data).blockVehicle, true);
  await act(async () => response(post, { id: "case-1" }));
  await act(async () => response(take("/vehicles/car-9/maintenance-impact", "get"), { vehicleId: "car-9", vehicleStatus: "MAINTENANCE", revision: "r",
    bookings: [{ bookingId: "next-trip", status: "CONFIRMED", startAt: "2026-11-04T17:00:00Z", endAt: "2026-11-06T16:59:59Z" }] }));
  const panel = container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]');
  assert.ok(panel);
  assert.match(panel.textContent, /Xe sự cố/);
  assert.match(panel.textContent, /Đơn next-trip · Đã xác nhận · 05\/11\/2026 – 06\/11\/2026/);

  setValue(form.querySelector('[name="description"]'), "Trầy nhẹ");
  form.querySelector('[name="blockVehicle"]').checked = false;
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const second = requests.filter((item) => item.config.url === "/incidents" && item.config.method === "post" && !item.claimed)[0];
  second.claimed = true;
  assert.equal(JSON.parse(second.config.data).blockVehicle, false);
  const reads = requests.filter((item) => item.config.url === "/vehicles/car-9/maintenance-impact").length;
  await act(async () => response(second, { id: "case-2" }));
  assert.equal(requests.filter((item) => item.config.url === "/vehicles/car-9/maintenance-impact").length, reads, "no new read without blocking");
});
