import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { fileURLToPath, URL } from "node:url";
import process from "node:process";
import { act, createElement } from "react";
import { AxiosError } from "axios";
import { JSDOM } from "jsdom";
import { createServer } from "vite";

const frontendRoot = fileURLToPath(new URL("../../..", import.meta.url));
const globals = new Map();
const roots = new Set();
const requests = [];
let dom;
let viteServer;
let apiClient;
let ApiItineraryPlannerPage;
let createRoot;
let MemoryRouter;
let AuthContext;
let AppRoutes;

test("ITIN-REDESIGN: Vietnam tomorrow, presets, custom hours and default start payload", async (t) => {
  t.mock.timers.enable({ apis: ["Date"], now: new Date("2026-12-31T18:30:00Z") });
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container); roots.add(root);
  try {
    await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
      createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
    await act(async () => resolve(take("/ai/locations"), [
      { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    ]));
    const date = container.querySelector('input[type="date"]');
    assert.equal(date.value, "2027-01-02", "tomorrow in Vietnam, across year boundary");
    assert.equal(date.min, "2027-01-01");
    assert.equal(date.max, "2027-04-01");
    const extra = [...container.querySelectorAll("details")].find(el => el.querySelector("summary").textContent === "Tùy chọn thêm");
    assert.equal(extra.open, false);
    assert.equal(extra.querySelector("select").value, "loc-1");
    const click = async label => act(async () => [...container.querySelectorAll("button")].find(b => b.textContent === label).click());
    const submit = async () => act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
    assert.equal(container.querySelectorAll('input[type="time"]').length, 0);
    await submit();
    const first = take("/ai/itineraries/preview", "post");
    const sent = JSON.parse(first.config.data);
    assert.equal(sent.startTime, "08:00"); assert.equal(sent.endTime, "17:00"); assert.equal(sent.startLocationId, "loc-1");
    await click("Buổi sáng 08:00–12:00");
    assert.equal(first.config.signal.aborted, true);
    const preview = { status: "VALIDATED", fingerprint: "fp", criteria: sent, items: [], totals: { totalTravelMinutes: 0, totalDistanceMeters: 0 } };
    await act(async () => resolve(first, preview));
    assert.equal(container.querySelector('[data-testid="plan-summary"]'), null, "late result stays discarded");
    await submit();
    const morning = take("/ai/itineraries/preview", "post");
    assert.deepEqual(JSON.parse(morning.config.data), { ...sent, endTime: "12:00" });
    await act(async () => resolve(morning, preview));
    assert.ok(container.querySelector('[data-testid="plan-summary"]'));
    await click("Tùy chỉnh");
    assert.equal(container.querySelector('[data-testid="plan-summary"]'), null, "changing preset clears result");
    assert.deepEqual([...container.querySelectorAll('input[type="time"]')].map(el => el.value), ["08:00", "12:00"]);
    await click("Buổi chiều 13:00–17:00");
    await submit();
    assert.deepEqual(JSON.parse(take("/ai/itineraries/preview", "post").config.data), { ...sent, startTime: "13:00" });
    const pressed = [...container.querySelectorAll('[aria-pressed="true"]')];
    assert.equal(pressed.length, 1); assert.equal(pressed[0].textContent, "Buổi chiều 13:00–17:00");
  } finally { await unmountAll(); t.mock.timers.reset(); }
});

for (const branchMode of ["none", "one-way", "return"]) {
  test(`ITIN-REDESIGN: summary and timeline ${branchMode}, preserve save guard`, async () => {
    resetRequests();
    const container = document.createElement("div"); document.body.append(container);
    const root = createRoot(container); roots.add(root);
    try {
      await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
        createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
      await act(async () => resolve(take("/ai/locations"), [
        { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
      ]));
      await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
      const req = take("/ai/itineraries/preview", "post");
      const journey = branchMode === "none" ? null : {
        outbound: { branchName: "Trạm A", travelMinutes: 10, distanceKm: 2 },
        inbound: branchMode === "return" ? { branchName: "Trạm A", travelMinutes: 15, distanceKm: 3 } : null,
        totalTravelMinutes: branchMode === "return" ? 30 : 15,
        totalDistanceKm: branchMode === "return" ? 6 : 3,
        finishTime: branchMode === "return" ? "09:30" : "09:15",
      };
      const criteria = JSON.parse(req.config.data);
      await act(async () => resolve(req, {
        status: "VALIDATED", fingerprint: "fp", criteria, orderedLocationIds: ["loc-1", "loc-2"],
        planSource: "BACKEND_SEARCH", branchJourney: journey,
        items: [
          { locationId: "loc-1", locationName: "Test A", arrival: "08:10", departure: "08:40", dwellMinutes: 30, travelToNextMinutes: 5, distanceToNextMeters: 1000, fullHoursDescription: "08:00–17:00", hoursEvidenceUrl: "https://example.com/hours" },
          { locationId: "loc-2", locationName: "Test B", arrival: "08:45", departure: "09:15", dwellMinutes: 30 },
        ], totals: { totalTravelMinutes: 5, totalDistanceMeters: 1000 },
      }));
      const expected = branchMode === "none" ? "2 điểm · 08:10 → 09:15 · 5 phút lái xe · 1.0 km"
        : branchMode === "return" ? "2 điểm · 08:10 → 09:30 · 30 phút lái xe · 6.0 km" : "2 điểm · 08:10 → 09:15 · 15 phút lái xe · 3.0 km";
      assert.equal(container.querySelector('[data-testid="plan-summary"]').textContent, expected);
      assert.equal(Boolean(container.querySelector('[data-testid="timeline-start-branch"]')), branchMode !== "none");
      assert.equal(Boolean(container.querySelector('[data-testid="timeline-return-branch"]')), branchMode === "return");
      const details = container.querySelector('[data-testid="plan-source"]').closest("details");
      assert.equal(details.open, false); assert.equal(details.querySelector("summary").textContent, "Xem chi tiết");
      assert.ok(details.textContent.includes("Lịch mở cửa: 08:00–17:00"));
      assert.equal(container.querySelectorAll("form").length, branchMode === "none" ? 2 : 1);
      assert.equal(Boolean(container.querySelector('[data-testid="branch-preview-only"]')), branchMode !== "none");
      assert.equal(requests.filter(r => r.config.url === "/itineraries").length, 0);
    } finally { await unmountAll(); }
  });
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}

test("ITIN-BRANCH-LOAD: failed load permits preview, retry restores active branches and branch interactions", async () => {
  resetRequests();
  const container = document.createElement("div"); document.body.append(container);
  const root = createRoot(container); roots.add(root);
  try {
    await act(async () => root.render(createElement(AuthContext.Provider,
      { value: { user: { id: "u1", role: "USER" } } },
      createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
    await act(async () => resolve(take("/ai/locations"), [
      { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    ]));
    // The mounted trip-route tab loads its own branches before the planner effect.
    await act(async () => resolve(take("/branches"), []));
    await act(async () => take("/branches").reject(new Error("Network Error")));
    const select = container.querySelector('[data-testid="start-branch"]');
    assert.equal(container.querySelector('form [role="alert"]').textContent, "Không tải được danh sách trạm.");
    const retry = container.querySelector('[data-testid="branch-load-retry"]');
    assert.equal(retry.textContent.trim(), "Thử lại");
    assert.equal(retry.type, "button");
    assert.deepEqual([...select.options].map(o => [o.value, o.textContent]), [["", "Không tính chặng từ trạm"]]);
    const submit = async () => act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
    assert.equal(container.querySelector('button[type="submit"]').disabled, false);
    await submit();
    const withoutBranch = take("/ai/itineraries/preview", "post");
    assert.equal(JSON.parse(withoutBranch.config.data).startBranchId, null, "existing contract sends no branch as null");
    await act(async () => retry.click());
    assert.equal(requests.filter(r => r.config.url === "/ai/itineraries/preview").length, 1, "retry never submits the plan");
    await act(async () => resolve(take("/branches"), [
      { id: "branch-1", name: "Trạm hoạt động", status: "ACTIVE" },
      { id: "branch-2", name: "Trạm ngừng hoạt động", status: "INACTIVE" },
    ]));
    assert.equal(container.querySelector('form [role="alert"]'), null);
    assert.equal(container.querySelector('[data-testid="branch-load-retry"]'), null);
    assert.deepEqual([...select.options].map(o => o.value), ["", "branch-1"]);
    assert.equal(select.options[1].textContent, "Trạm hoạt động");
    assert.equal(container.querySelector('input[type="checkbox"]'), null);
    await act(async () => {
      select.value = "branch-1";
      select.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
    });
    const checkbox = container.querySelector('input[type="checkbox"]');
    assert.ok(checkbox.closest("label").textContent.includes("Quay về trạm"));
    await act(async () => checkbox.click());
    assert.equal(checkbox.checked, true);
    await submit();
    const withBranch = take("/ai/itineraries/preview", "post");
    const criteria = JSON.parse(withBranch.config.data);
    assert.equal(criteria.startBranchId, "branch-1");
    assert.equal(criteria.returnToBranch, true);
    await act(async () => resolve(withBranch, {
      status: "VALIDATED", fingerprint: "fp", criteria, orderedLocationIds: ["loc-1"],
      items: [], totals: { totalTravelMinutes: 0, totalDistanceMeters: 0 },
      branchJourney: { outbound: { branchName: "Trạm hoạt động", travelMinutes: 10, distanceKm: 2 },
        totalTravelMinutes: 10, totalDistanceKm: 2, finishTime: "09:00" },
    }));
    assert.equal(select.closest('[role="tabpanel"]').querySelectorAll("form").length, 1, "branch journey has no save form in the plan panel");
    assert.equal(container.querySelector('[data-testid="branch-preview-only"]').textContent,
      "Hành trình xuất phát từ chi nhánh hiện chỉ xem trước, chưa lưu được. Bỏ chọn chi nhánh để lưu hành trình.");
    await act(async () => {
      select.value = "";
      select.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
    });
    assert.equal(container.querySelector('input[type="checkbox"]'), null);
    await submit();
    const cleared = JSON.parse(take("/ai/itineraries/preview", "post").config.data);
    assert.equal(cleared.startBranchId, null);
    assert.equal(cleared.returnToBranch, false);
    await act(async () => {
      select.value = "branch-1";
      select.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
    });
    assert.equal(container.querySelector('input[type="checkbox"]').checked, false, "clearing resets the return choice");
    assert.equal(requests.filter(r => r.config.url === "/itineraries").length, 0);
  } finally { await unmountAll(); }
});

function take(url, method = "get") {
  const request = requests.find(
    (item) => !item.claimed && item.config.url === url && (item.config.method || "get").toLowerCase() === method
  );
  assert.ok(
    request,
    `expected ${method.toUpperCase()} ${url}; seen: ${requests
      .map((item) => `${item.config.method} ${item.config.url}`)
      .join(", ")}`
  );
  request.claimed = true;
  return request;
}

function resolve(request, data, status = 200) {
  request.resolve({ config: request.config, data, headers: {}, status, statusText: "OK" });
}

function resetRequests() {
  requests.length = 0;
  apiClient.defaults.adapter = (config) => {
    const request = { ...deferred(), config, claimed: false };
    requests.push(request);
    return request.promise;
  };
}

async function unmountAll() {
  for (const root of roots) await act(async () => root.unmount());
  roots.clear();
  document.body.replaceChildren();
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
    IS_REACT_ACT_ENVIRONMENT: true,
  })) {
    globals.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
    Object.defineProperty(globalThis, name, { configurable: true, value, writable: true });
  }

  ({ createRoot } = await import("react-dom/client"));
  const rrd = await import("react-router-dom");
  MemoryRouter = rrd.MemoryRouter;

  viteServer = await createServer({
    configFile: `${frontendRoot}/vite.config.js`,
    root: frontendRoot,
    appType: "custom",
    logLevel: "error",
    optimizeDeps: { noDiscovery: true },
    server: { middlewareMode: true },
  });

  const clientModule = await viteServer.ssrLoadModule("/src/api/client.js");
  apiClient = clientModule.default;

  const pageModule = await viteServer.ssrLoadModule("/src/pages/api/ApiItineraryPlannerPage.jsx");
  ApiItineraryPlannerPage = pageModule.default;

  const authModule = await viteServer.ssrLoadModule("/src/context/AuthContext.jsx");
  AuthContext = authModule.default || authModule.AuthContext;
  ({ default: AppRoutes } = await viteServer.ssrLoadModule("/src/routes/AppRoutes.jsx"));
});

for (const role of [null, "STAFF", "ADMIN", "USER"]) {
  test(`actual itinerary route admits only USER (${role || "guest"})`, async () => {
    resetRequests();
    const container = document.createElement("div");document.body.append(container);
    const root = createRoot(container);roots.add(root);
    const user = role ? { id: "route-user", role, fullName: "Fixture" } : null;
    await act(async () => root.render(createElement(AuthContext.Provider,
      { value: { user, isAuthenticated: Boolean(user), loading: false } },
      createElement(MemoryRouter, { initialEntries: ["/ai/itinerary"] }, createElement(AppRoutes)))));
    if (!role) assert.ok(container.querySelector('input[type="email"]'), "guest redirected to login");
    else if (role !== "USER") assert.ok(container.textContent.includes("Không có quyền truy cập"));
    else assert.ok(container.textContent.includes("Lập kế hoạch hành trình 1 ngày"));
    assert.equal(requests.filter(r => r.config.url === "/ai/locations").length, role === "USER" ? 1 : 0);
    await unmountAll();
  });
}

after(async () => {
  await unmountAll();
  if (viteServer) await viteServer.close();
  for (const [name, descriptor] of globals.entries()) {
    if (descriptor) Object.defineProperty(globalThis, name, descriptor);
    else delete globalThis[name];
  }
});

for (const stage of ["preview", "save"]) {
  for (const action of ["switch", "logout", "unmount"]) {
    test(`planner ${stage}: ${action} aborts request and ignores its late result`, async () => {
      resetRequests();
      const container = document.createElement("div");
      document.body.append(container);
      const root = createRoot(container);
      roots.add(root);
      const render = (user) => root.render(createElement(AuthContext.Provider, { value: { user } },
        createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage))));
      await act(async () => render({ id: "u1", role: "USER" }));
      await act(async () => resolve(take("/ai/locations"), [
        { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
        { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
      ]));
      await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
      let pending = take("/ai/itineraries/preview", "post");
      const preview = {
        status: "VALIDATED", fingerprint: "fp", orderedLocationIds: ["loc-1", "loc-2"],
        criteria: { tripDate: "2026-10-25", startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
        items: [], totals: { totalDwellMinutes: 60, totalTravelMinutes: 5, totalDistanceMeters: 1000 },
      };
      if (stage === "save") {
        await act(async () => resolve(pending, preview));
        await act(async () => container.querySelectorAll("form")[1].dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
        pending = take("/itineraries", "post");
      }
      await act(async () => {
        if (action === "unmount") { root.unmount(); roots.delete(root); }
        else render(action === "logout" ? null : { id: "u2", role: "USER" });
      });
      assert.equal(pending.config.signal.aborted, true, `${stage} canceled on ${action}`);
      await act(async () => resolve(pending, stage === "preview" ? preview : { id: "previous-user-plan" }));
      assert.ok(!container.textContent.includes("HÀNH TRÌNH KHẢ THI"));
      assert.equal(container.querySelector('a[href*="previous-user-plan"]'), null);
      assert.ok(container.querySelectorAll("form").length <= 1, "no stale save form");
      await unmountAll();
    });
  }
}

test("ApiItineraryPlannerPage: criteria change aborts pending preview and rejects late responses", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);

  // Mount
  await act(async () => {
    root.render(
      createElement(
        AuthContext.Provider,
        { value: { user: { id: "u1", role: "USER", fullName: "Khách test" }, token: "mock-token" } },
        createElement(
          MemoryRouter,
          null,
          createElement(ApiItineraryPlannerPage)
        )
      )
    );
  });

  // 1. Initial listActiveLocations
  const locReq = take("/ai/locations");
  await act(async () => {
    resolve(locReq, [
      {
        id: "loc-1",
        name: "Bảo tàng Chăm",
        categoryId: "cat-1",
        categoryName: "Văn hóa",
        metadata: { durationMinutes: 60 },
      },
      {
        id: "loc-2",
        name: "Ngũ Hành Sơn",
        categoryId: "cat-2",
        categoryName: "Thắng cảnh",
        metadata: { durationMinutes: 90 },
      },
    ]);
  });

  // Verify initial date is rendered
  const dateInput = container.querySelector("input[type='date']");
  assert.ok(dateInput, "Phải có trường ngày");
  // P2-BRANCH labels (owner 04/12/2026): the pickup station comes before the first sightseeing stop.
  const labels = [...container.querySelectorAll("label.field > span:first-child")].map((el) => el.textContent);
  const station = labels.indexOf("Trạm nhận xe – xuất phát (không bắt buộc)");
  const firstStop = labels.indexOf("Điểm tham quan đầu tiên");
  assert.ok(station >= 0 && firstStop > station, `station before first stop: ${labels.join(" / ")}`);
  assert.equal(labels.includes("Điểm xuất phát"), false, "the old ambiguous label is gone");
  assert.ok(labels.includes("Ngày xuất phát") && !labels.includes("Ngày hành trình"), "the date is the departure day");
  assert.match(dateInput.value, /^\d{4}-\d{2}-\d{2}$/, "Ngày khởi tạo phải theo format YYYY-MM-DD");

  // 2. Bấm submit Xem trước kế hoạch (Preview)
  const submitBtn = container.querySelector("button[type='submit']");
  assert.ok(submitBtn, "Phải có nút Xem trước");

  await act(async () => {
    submitBtn.click();
  });

  const previewReq1 = take("/ai/itineraries/preview", "post");
  assert.ok(previewReq1, "Phải gửi request preview");

  // 3. Đổi input giờ bắt đầu trong khi request preview đang bay (Pending)
  const timeInput = [...container.querySelectorAll("select")].filter((el) => el.dataset.testid !== "start-branch")[1];
  assert.ok(timeInput, "Phải có trường giờ");

  await act(async () => {
    timeInput.value = "cat-2";
    timeInput.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
  });
  assert.equal(timeInput.value, "cat-2", "criteria actually changed");
  assert.equal(previewReq1.config.signal.aborted, true, "old preview aborted");

  // 4. Phản hồi trễ từ previewReq1 trả về sau khi criteria đã đổi
  await act(async () => {
    resolve(previewReq1, {
      status: "VALIDATED",
      fingerprint: "stale-fingerprint-old",
      criteria: { tripDate: dateInput.value, startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
      items: [
        { sortOrder: 1, locationId: "loc-1", locationName: "Bảo tàng Chăm", arrival: "09:00", departure: "10:00", dwellMinutes: 60 },
      ],
      totals: { totalDwellMinutes: 60, totalWaitMinutes: 0, totalTravelMinutes: 0, totalDistanceMeters: 0, locationCount: 1 },
      orderedLocationIds: ["loc-1"],
    });
  });

  // 5. Kết quả preview cũ KHÔNG ĐƯỢC PHÉP hiển thị hoặc cho phép Lưu
  assert.equal(container.querySelectorAll("form").length, 1, "old preview cannot restore save form");
  assert.ok(!container.textContent.includes("HÀNH TRÌNH KHẢ THI"));

  await unmountAll();
});

test("ApiItineraryPlannerPage: unmount cleans up preview abort controller without error", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);

  await act(async () => {
    root.render(
      createElement(
        AuthContext.Provider,
        { value: { user: { id: "u1", role: "USER", fullName: "Khách test" }, token: "mock-token" } },
        createElement(
          MemoryRouter,
          null,
          createElement(ApiItineraryPlannerPage)
        )
      )
    );
  });

  const locReq = take("/ai/locations");
  let aborted = false;
  locReq.config.signal?.addEventListener?.("abort", () => {
    aborted = true;
  });

  // Unmount ngay khi đang tải
  await act(async () => {
    root.unmount();
  });
  roots.delete(root);
  assert.strictEqual(aborted, true, "pending locations request must be aborted on unmount");

  // Không ném exception và controller đã được cleanup
  assert.ok(true, "Unmount an toàn không rò rỉ");
  document.body.replaceChildren();
});

test("ApiItineraryPlannerPage: network interruption or timeout on save displays verification advice", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);

  await act(async () => {
    root.render(
      createElement(
        AuthContext.Provider,
        { value: { user: { id: "u1", role: "USER", fullName: "Khách test" }, token: "mock-token" } },
        createElement(
          MemoryRouter,
          null,
          createElement(ApiItineraryPlannerPage)
        )
      )
    );
  });

  const locReq = take("/ai/locations");
  await act(async () => {
    resolve(locReq, [
      { id: "loc-1", name: "Bảo tàng Chăm", categoryId: "cat-1", categoryName: "Văn hóa", metadata: { durationMinutes: 60 } },
      { id: "loc-2", name: "Ngũ Hành Sơn", categoryId: "cat-2", categoryName: "Thắng cảnh", metadata: { durationMinutes: 90 } },
    ]);
  });

  const submitBtn = container.querySelector("button[type='submit']");
  await act(async () => {
    submitBtn.click();
  });

  const previewReq = take("/ai/itineraries/preview", "post");
  await act(async () => {
    resolve(previewReq, {
      status: "VALIDATED",
      fingerprint: "valid-fp-save-test",
      criteria: { tripDate: "2026-10-25", startTime: "08:00", endTime: "17:00", startLocationId: "loc-1" },
      items: [
        { sortOrder: 1, locationId: "loc-1", locationName: "Bảo tàng Chăm", arrival: "08:00", departure: "09:00", dwellMinutes: 60 },
        { sortOrder: 2, locationId: "loc-2", locationName: "Ngũ Hành Sơn", arrival: "09:30", departure: "11:00", dwellMinutes: 90 },
      ],
      totals: { totalDwellMinutes: 150, totalWaitMinutes: 0, totalTravelMinutes: 30, totalDistanceMeters: 15000, locationCount: 2 },
      orderedLocationIds: ["loc-1", "loc-2"],
    });
  });

  // Nút Lưu phải xuất hiện
  const forms = container.querySelectorAll("form");
  assert.equal(forms.length, 2, "Form lưu phải xuất hiện sau khi preview thành công");
  const saveBtn = forms[1].querySelector("button[type='submit']");
  assert.ok(saveBtn, "Nút Lưu phải hiển thị");

  await act(async () => {
    saveBtn.click();
  });

  const saveReq = take("/itineraries", "post");
  assert.ok(saveReq, "Phải gửi request POST /itineraries");
  assert.equal(container.querySelector("fieldset").disabled, true, "criteria locked while saving");
  const previewCount = requests.filter(r => r.config.url === "/ai/itineraries/preview").length;
  await act(async () => submitBtn.click());
  assert.equal(requests.filter(r => r.config.url === "/ai/itineraries/preview").length, previewCount);
  await act(async () => saveBtn.click());
  assert.equal(requests.filter(r => r.config.url === "/itineraries").length, 1, "no duplicate POST");

  // Giả lập lỗi timeout mạng (ECONNABORTED)
  await act(async () => {
    saveReq.reject(new AxiosError("timeout of 10000ms exceeded", "ECONNABORTED", saveReq.config, undefined, undefined));
  });

  // Kiểm tra UI hiển thị thông điệp an toàn
  assert.ok(
    container.textContent.includes("kiểm tra danh sách 'Hành trình đã lưu'"),
    "Phải hướng dẫn người dùng kiểm tra danh sách đã lưu khi gặp timeout"
  );
  assert.equal(container.querySelector("fieldset").disabled, false, "save failure releases criteria");
  assert.equal(saveBtn.disabled, false, "no stranded saving flag");

  await unmountAll();
});

test("P2-M2.3 (G7.4): a lost save response is never re-sent by the UI; only the customer's own click sends again", async () => {
  for (const [code, message] of [["ERR_NETWORK", "Network Error"], ["ECONNABORTED", "timeout of 65000ms exceeded"]]) {
    resetRequests();
    const container = document.createElement("div");
    document.body.append(container);
    const root = createRoot(container);
    roots.add(root);
    await act(async () => {
      root.render(createElement(AuthContext.Provider,
        { value: { user: { id: "u1", role: "USER", fullName: "Khách test" }, token: "mock-token" } },
        createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage))));
    });
    await act(async () => resolve(take("/ai/locations"), [
      { id: "loc-1", name: "Bảo tàng Chăm", categoryId: "cat-1", categoryName: "Văn hóa", metadata: { durationMinutes: 60 } },
      { id: "loc-2", name: "Ngũ Hành Sơn", categoryId: "cat-2", categoryName: "Thắng cảnh", metadata: { durationMinutes: 90 } },
    ]));
    await act(async () => container.querySelector("button[type='submit']").click());
    await act(async () => resolve(take("/ai/itineraries/preview", "post"), {
      status: "VALIDATED",
      fingerprint: "fp-lost-response",
      criteria: { tripDate: "2026-10-25", startTime: "08:00", endTime: "17:00", startLocationId: "loc-1" },
      items: [
        { sortOrder: 1, locationId: "loc-1", locationName: "Bảo tàng Chăm", arrival: "08:00", departure: "09:00", dwellMinutes: 60 },
        { sortOrder: 2, locationId: "loc-2", locationName: "Ngũ Hành Sơn", arrival: "09:30", departure: "11:00", dwellMinutes: 90 },
      ],
      totals: { totalDwellMinutes: 150, totalWaitMinutes: 0, totalTravelMinutes: 30, totalDistanceMeters: 15000, locationCount: 2 },
      orderedLocationIds: ["loc-1", "loc-2"],
    }));
    const posts = () => requests.filter((r) => r.config.url === "/itineraries" && r.config.method === "post");
    const saveBtn = container.querySelectorAll("form")[1].querySelector("button[type='submit']");
    await act(async () => saveBtn.click());
    const first = take("/itineraries", "post");
    assert.equal(first.config.timeout, 65000, `${code}: the page's save uses the long timeout`);

    // The response is lost: the request never reached a verdict the UI can see.
    await act(async () => first.reject(new AxiosError(message, code, first.config, {}, undefined)));
    await act(async () => { await new Promise((done) => setTimeout(done, 50)); });
    assert.equal(posts().length, 1, `${code}: no automatic second POST after a lost response`);
    assert.ok(container.textContent.includes("Trạng thái lưu có thể chưa rõ"), `${code}: outcome reported as unknown`);
    assert.ok(container.textContent.includes("kiểm tra danh sách 'Hành trình đã lưu'"), `${code}: check the saved list first`);
    assert.ok(!container.textContent.includes("đã được lưu thành công"), `${code}: never claims success`);

    // Regression: the customer may still choose to send again, and that is the only way a second POST happens.
    await act(async () => saveBtn.click());
    assert.equal(posts().length, 2, `${code}: a second POST only after the customer's click`);
    await act(async () => resolve(take("/itineraries", "post"), { id: "trip-2" }, 201));
    assert.ok(container.textContent.includes("đã được lưu thành công"));
    await unmountAll();
    document.body.replaceChildren();
  }
});

test("G6.4: preview shows plan source, candidate set and a distinct explanation per status", async () => {
  const outcomes = [
    { status: "VALIDATED", planSource: "BACKEND_SEARCH", expect: ["HÀNH TRÌNH KHẢ THI", "Thứ tự do hệ thống tính", "Đã xét 2 địa điểm", "Không dùng Test C: thiếu thời lượng"] },
    { status: "NO_FEASIBLE_PLAN", planSource: "BACKEND_SEARCH", expect: ["KHÔNG CÓ THỨ TỰ KHẢ THI", "Đã xét mọi thứ tự 2–4 điểm", "Đã xét toàn bộ 1 thứ tự"] },
    { status: "NEEDS_DATA", planSource: null, expect: ["THIẾU DỮ LIỆU KIỂM CHỨNG", "không phải kết luận"] },
    { status: "UNAVAILABLE", planSource: null, expect: ["DỊCH VỤ TẠM THỜI GIÁN ĐOẠN", "chưa thể kết luận"] },
  ];
  for (const outcome of outcomes) {
    resetRequests();
    const container = document.createElement("div");
    document.body.append(container);
    const root = createRoot(container);
    roots.add(root);
    await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
      createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
    await act(async () => resolve(take("/ai/locations"), [
      { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
      { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
      { id: "loc-3", name: "Test C", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    ]));
    await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
    const validated = outcome.status === "VALIDATED";
    await act(async () => resolve(take("/ai/itineraries/preview", "post"), {
      status: outcome.status, planSource: outcome.planSource,
      fingerprint: validated ? "fp" : null, orderedLocationIds: ["loc-1", "loc-2"],
      criteria: { tripDate: "2026-10-25", startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
      items: [], totals: validated ? { totalDwellMinutes: 60, totalTravelMinutes: 5, totalDistanceMeters: 1000 } : null,
      notices: outcome.status === "NO_FEASIBLE_PLAN" ? ["Đã xét toàn bộ 1 thứ tự 2–4 điểm trong 2 địa điểm ứng viên; không có thứ tự khả thi."] : [],
      candidateSet: outcome.status === "UNAVAILABLE" ? null : {
        eligibleCount: 2, candidateIds: ["loc-1", "loc-2"], truncatedLocationIds: [],
        excluded: [{ locationId: "loc-3", reason: "MISSING_DURATION" }],
      },
    }));
    for (const text of outcome.expect) assert.ok(container.textContent.includes(text), `${outcome.status}/${outcome.planSource}: ${text}`);
    if (outcome.status === "UNAVAILABLE") assert.equal(container.querySelector('[data-testid="candidate-set"]'), null);
    if (!validated) assert.equal(container.querySelector('[data-testid="plan-source"]'), null);
    await unmountAll();
  }
});

test("G5: a validated plan shows the explanation block with who wrote it, as plain text", async () => {
  const items = [
    { sortOrder: 1, locationId: "loc-1", locationName: "Test A", categoryName: "Test", arrival: "09:00", departure: "09:30", dwellMinutes: 30, waitMinutes: 0, travelToNextMinutes: 5, distanceToNextMeters: 1000 },
    { sortOrder: 2, locationId: "loc-2", locationName: "Test B", categoryName: "Test", arrival: "09:35", departure: "10:05", dwellMinutes: 30, waitMinutes: 0, travelToNextMinutes: null, distanceToNextMeters: null },
  ];
  const cases = [
    { explanation: { source: "GEMINI", summary: "Lịch trình 2 điểm từ 09:00.", fallbackReason: null,
        stops: [{ locationId: "loc-1", note: "<b>Đến</b> lúc 09:00." }, { locationId: "loc-2", note: "Đến lúc 09:35." }] },
      expect: ["Giải thích", "lời giải thích do Gemini viết và đã được kiểm tra khớp số liệu", "Lịch trình 2 điểm từ 09:00.", "Test A:", "<b>Đến</b> lúc 09:00.", "Test B:"], notes: 2 },
    { explanation: { source: "TEMPLATE", summary: "Lịch trình gồm 2 điểm.", fallbackReason: "QUOTA",
        stops: [{ locationId: "loc-2", note: "lệch" }, { locationId: "loc-1", note: "lệch" }] },
      expect: ["đây là giải thích mẫu của hệ thống vì Gemini đã hết hạn mức", "Lịch trình gồm 2 điểm."], notes: 0 },
    { explanation: undefined, expect: [], notes: 0 },
  ];
  for (const testCase of cases) {
    resetRequests();
    const container = document.createElement("div");
    document.body.append(container);
    const root = createRoot(container);
    roots.add(root);
    await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
      createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
    await act(async () => resolve(take("/ai/locations"), [
      { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
      { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    ]));
    await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
    await act(async () => resolve(take("/ai/itineraries/preview", "post"), {
      status: "VALIDATED", planSource: "BACKEND_SEARCH", fingerprint: "fp", orderedLocationIds: ["loc-1", "loc-2"],
      criteria: { tripDate: "2026-10-25", startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
      items, totals: { totalDwellMinutes: 60, totalTravelMinutes: 5, totalDistanceMeters: 1000 }, notices: [],
      candidateSet: null, explanation: testCase.explanation,
    }));
    const block = container.querySelector('[data-testid="itinerary-explanation"]');
    assert.ok(container.textContent.includes("HÀNH TRÌNH KHẢ THI"));
    if (!testCase.explanation) {
      assert.equal(block, null, "no explanation, no block");
    } else {
      assert.ok(block, testCase.explanation.source);
      assert.equal(block.dataset.source, testCase.explanation.source);
      for (const text of testCase.expect) assert.ok(block.textContent.includes(text), `${testCase.explanation.source}: ${text}`);
      assert.equal(block.querySelectorAll("li").length, testCase.notes);
      assert.equal(block.querySelector("b"), null, "model text is never rendered as markup");
      assert.equal(block.querySelector("a"), null);
    }
    await unmountAll();
  }
});

test("DR1: a location left out for missing duration is named, not shown by id, and stays unselectable", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
    createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
  await act(async () => resolve(take("/ai/locations"), [
    { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    { id: "3f1c2a9e-0000-4000-8000-00000000beac", name: "Bãi biển Không Thời Lượng", categoryId: "c2", categoryName: "Biển", metadata: null },
    { id: "7a8b9c0d-0000-4000-8000-00000000b41d", name: "Cầu Thiếu Dữ Liệu", categoryId: "c2", categoryName: "Biển", metadata: { durationMinutes: null } },
  ]));
  const optionTexts = [...container.querySelectorAll("select option")].map((o) => o.textContent);
  assert.ok(!optionTexts.some((t) => t.includes("Bãi biển Không Thời Lượng") || t.includes("Cầu Thiếu Dữ Liệu")),
    "locations without a duration are not offered as start or category");
  assert.ok(!optionTexts.some((t) => t.includes("Biển")), "their category is not offered either");
  await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  await act(async () => resolve(take("/ai/itineraries/preview", "post"), {
    status: "NO_FEASIBLE_PLAN", planSource: "BACKEND_SEARCH", fingerprint: null,
    orderedLocationIds: ["loc-1", "loc-2"], items: [], totals: null, notices: [],
    criteria: { tripDate: "2026-10-25", startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
    candidateSet: {
      eligibleCount: 2, candidateIds: ["loc-1", "loc-2"], truncatedLocationIds: [],
      excluded: [
        { locationId: "3f1c2a9e-0000-4000-8000-00000000beac", reason: "MISSING_DURATION" },
        { locationId: "7a8b9c0d-0000-4000-8000-00000000b41d", reason: "MISSING_DURATION" },
      ],
    },
  }));
  const text = container.textContent;
  assert.ok(text.includes("Không dùng Bãi biển Không Thời Lượng: thiếu thời lượng tham quan."));
  assert.ok(text.includes("Không dùng Cầu Thiếu Dữ Liệu: thiếu thời lượng tham quan."));
  assert.ok(!text.includes("3f1c2a9e-0000-4000-8000-00000000beac"), "the raw id of a named location is never shown");
  assert.ok(!text.includes("7a8b9c0d-0000-4000-8000-00000000b41d"), "the raw id of a named location is never shown");
  await unmountAll();
});

test("G6-R1: early-closed start is explained by its notice, never as an exhaustive search", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
    createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
  await act(async () => resolve(take("/ai/locations"), [
    { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
  ]));
  await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const closedNotice = "Địa điểm bắt đầu 'Test A' đóng cửa vào ngày 2026-10-25.";
  await act(async () => resolve(take("/ai/itineraries/preview", "post"), {
    status: "NO_FEASIBLE_PLAN", planSource: null, candidateSet: null, fingerprint: null,
    orderedLocationIds: ["loc-1"], items: [], totals: null, notices: [closedNotice],
    criteria: { tripDate: "2026-10-25", startTime: "09:00", endTime: "17:00", startLocationId: "loc-1" },
  }));
  const text = container.textContent;
  assert.ok(text.includes("KHÔNG CÓ THỨ TỰ KHẢ THI"));
  assert.ok(text.includes(closedNotice), "the backend's start-closed notice is shown");
  assert.ok(text.includes("dừng trước khi xét"), "explains that no order was examined");
  assert.ok(!text.includes("Đã xét mọi thứ tự"), "must not claim an exhaustive search");
  assert.equal(container.querySelector('[data-testid="candidate-set"]'), null);
  assert.equal(container.querySelector('[data-testid="plan-source"]'), null);
  await unmountAll();
});


test("RT-ITIN-NOPLAN: a checked suggestion is sent only after the customer clicks it", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  await act(async () => root.render(createElement(AuthContext.Provider, { value: { user: { id: "u1", role: "USER" } } },
    createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
  await act(async () => resolve(take("/ai/locations"), [
    { id: "loc-1", name: "Test A", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
    { id: "loc-2", name: "Test B", categoryId: "c1", categoryName: "Test", metadata: { durationMinutes: 30 } },
  ]));
  await act(async () => container.querySelector("form").dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const first = take("/ai/itineraries/preview", "post");
  const sent = JSON.parse(first.config.data);
  await act(async () => resolve(first, {
    status: "NO_FEASIBLE_PLAN", planSource: "BACKEND_SEARCH", fingerprint: null, orderedLocationIds: ["loc-1", "loc-2"],
    criteria: { tripDate: sent.tripDate, startTime: sent.startTime, endTime: sent.endTime, startLocationId: "loc-1" },
    items: [], totals: null,
    notices: ["Lý do với từng điểm sau điểm đầu 'Test A': tham quan xong sau giờ kết thúc 17:00: Test B."],
    candidateSet: { eligibleCount: 2, candidateIds: ["loc-1", "loc-2"], truncatedLocationIds: [], excluded: [] },
    suggestions: [
      { kind: "LATER_END", startTime: sent.startTime, endTime: "18:00", startLocationId: "loc-1", startLocationName: "Test A", locationCount: 2 },
      { kind: "OTHER_START", startTime: sent.startTime, endTime: sent.endTime, startLocationId: "loc-2", startLocationName: "Test B", locationCount: 2 },
    ],
  }));
  assert.ok(container.textContent.includes("Lý do với từng điểm"), "the reason notice is shown");
  const buttons = [...container.querySelectorAll('[data-testid="plan-suggestions"] button')];
  assert.deepEqual(buttons.map((b) => b.textContent), ["Kết thúc lúc 18:00 (hành trình 2 điểm)", "Xuất phát từ Test B (hành trình 2 điểm)"]);
  assert.equal(container.querySelector('[data-testid="no-plan-hint"]'), null);
  assert.equal(requests.filter((r) => r.config.url === "/ai/itineraries/preview").length, 1, "nothing is resent on its own");

  await act(async () => buttons[1].click());
  const second = take("/ai/itineraries/preview", "post");
  assert.deepEqual(JSON.parse(second.config.data), { ...sent, startLocationId: "loc-2" },
    "only the suggested start changes; date, times and preferred category stay the customer's");
  const startSelect = [...container.querySelectorAll("select")].find((el) => [...el.options].some((o) => o.value === "loc-2"));
  assert.equal(startSelect.value, "loc-2", "the form shows the criteria that were sent");
  await unmountAll();
});

test("RT-TABS: verified USER switches panels without unmounting the plan form", async () => {
  resetRequests();
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  try {
    await act(async () => root.render(createElement(AuthContext.Provider,
      { value: { user: { id: "tabs-user", role: "USER", emailVerified: true } } },
      createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
    const tablist = container.querySelector('[role="tablist"]');
    assert.equal(tablist?.getAttribute("aria-label"), "Phần của trang lập hành trình");
    const tabs = [...tablist.querySelectorAll('[role="tab"]')];
    assert.deepEqual(tabs.map((tab) => tab.textContent), ["Kế hoạch tham quan", "Lộ trình chuyến đi"]);
    const panels = [...container.querySelectorAll('[role="tabpanel"]')];
    assert.equal(panels.length, 2);
    const [plan, route] = tabs.map((tab) => document.getElementById(tab.getAttribute("aria-controls")));
    assert.equal(tabs[0].getAttribute("aria-selected"), "true");
    assert.equal(tabs[1].getAttribute("aria-selected"), "false");
    assert.equal(plan.hidden, false);
    assert.equal(route.hidden, true);
    const form = plan.querySelector("form");
    assert.ok(form);
    assert.equal(form.querySelector('button[type="submit"]').textContent, "Lập lịch");
    assert.ok(plan.textContent.includes("Nguyên tắc tính toán:"));
    // RT-ITIN-P1A: OSRM legs are estimates; the page must not claim exact or real-traffic timing.
    assert.ok(plan.textContent.includes("ước tính lái xe của OSRM"));
    assert.ok(plan.textContent.includes("chưa tính tắc đường"));
    assert.doesNotMatch(container.textContent, /đo chính xác|thời gian thực tế/);
    const routeRegion = route.querySelector('section[aria-label="Gợi ý lộ trình"]');
    assert.ok(routeRegion);
    assert.equal(routeRegion.querySelector("h2").textContent, "Gợi ý lộ trình");
    await act(async () => tabs[1].click());
    assert.equal(tabs[1].getAttribute("aria-selected"), "true");
    assert.equal(tabs[0].getAttribute("aria-selected"), "false");
    assert.equal(route.hidden, false);
    assert.equal(plan.hidden, true);
    assert.equal(plan.querySelector("form"), form);
    assert.equal(form.isConnected, true);
    assert.equal(route.querySelector('section[aria-label="Gợi ý lộ trình"]'), routeRegion);
    await act(async () => tabs[0].click());
    assert.equal(plan.hidden, false);
    assert.equal(route.hidden, true);
    assert.equal(plan.querySelector("form"), form);
  } finally {
    await unmountAll();
  }
});

for (const user of [
  { id: "pending-user", role: "USER", emailVerified: false },
  { id: "staff-user", role: "STAFF" },
  { id: "admin-user", role: "ADMIN" },
  null,
]) {
  test(`RT-TABS: ${user?.role || "guest"} without access has no tablist or route panel`, async () => {
    resetRequests();
    const container = document.createElement("div");
    document.body.append(container);
    const root = createRoot(container);
    roots.add(root);
    try {
      await act(async () => root.render(createElement(AuthContext.Provider, { value: { user } },
        createElement(MemoryRouter, null, createElement(ApiItineraryPlannerPage)))));
      assert.equal(container.querySelector('[role="tablist"]'), null);
      assert.equal(container.querySelector('[role="tabpanel"]'), null);
      assert.equal(container.querySelector('section[aria-label="Gợi ý lộ trình"]'), null);
      assert.ok(!container.textContent.includes("Gợi ý lộ trình"));
      const form = container.querySelector("form");
      assert.ok(form);
      assert.equal(form.closest("[hidden]"), null);
      assert.ok(container.textContent.includes("Nguyên tắc tính toán:"));
      if (user?.emailVerified === false) {
        assert.equal(container.querySelector('a[href="/verify-email"]').textContent, "xác thực email");
        assert.ok(container.textContent.includes("trước khi dùng AI lập hoặc lưu hành trình."));
        assert.equal(form.querySelector('button[type="submit"]').disabled, true);
      }
    } finally {
      await unmountAll();
    }
  });
}
