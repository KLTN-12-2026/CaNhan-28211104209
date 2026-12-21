// NV3 (21/12/2026): condition photos on the vehicle page, the booking page (customer answer, Staff upload) and the fleet card.
import assert from "node:assert/strict";
import { after, afterEach, before, beforeEach, test } from "node:test";
import { fileURLToPath, URL } from "node:url";
import process from "node:process";
import { createElement, act } from "react";
import { AxiosError } from "axios";
import { JSDOM } from "jsdom";
import { createServer } from "vite";

const frontendRoot = fileURLToPath(new URL("../../..", import.meta.url));
const globalDescriptors = new Map();
const mountedRoots = new Set();
const requests = [];

let dom;
let apiClient;
let setAuthInterceptors;
let AuthProvider;
let Condition;
let MemoryRouter;
let createRoot;
let viteServer;
let originalAdapter;

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

function installDomGlobal(name, value) {
  globalDescriptors.set(name, Object.getOwnPropertyDescriptor(globalThis, name));
  Object.defineProperty(globalThis, name, {
    configurable: true,
    writable: true,
    value,
  });
}

function takeRequest(url) {
  const request = requests.find(
    (candidate) => candidate.config.url === url && !candidate.claimed,
  );
  assert.ok(request, `expected an unclaimed request for ${url}`);
  request.claimed = true;
  return request;
}

function fulfill(request, data, status = 200) {
  request.resolve({
    config: request.config,
    data,
    headers: {},
    status,
    statusText: status === 200 ? "OK" : "HTTP response",
  });
}

function rejectWithStatus(request, status, data = { message: "Error" }) {
  const response = {
    config: request.config,
    data,
    headers: {},
    status,
    statusText: status === 409 ? "Conflict" : "Error",
  };
  request.reject(
    new AxiosError(
      `Request failed with status code ${status}`,
      status === 409 ? "ERR_BAD_REQUEST" : "ERR_NETWORK",
      request.config,
      undefined,
      response,
    ),
  );
}

function changeValue(element, value) {
  const prototype = element instanceof dom.window.HTMLTextAreaElement
    ? dom.window.HTMLTextAreaElement.prototype
    : element instanceof dom.window.HTMLSelectElement
      ? dom.window.HTMLSelectElement.prototype
      : dom.window.HTMLInputElement.prototype;
  const setter = Object.getOwnPropertyDescriptor(prototype, "value")?.set;
  if (setter) {
    setter.call(element, value);
  } else {
    element.value = value;
  }
  element.dispatchEvent(new dom.window.Event("input", { bubbles: true }));
  element.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
}

async function mount(element) {
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  mountedRoots.add(root);
  await act(async () => {
    root.render(element);
  });
  return {
    container,
    unmount: async () => {
      await act(async () => {
        root.unmount();
      });
      mountedRoots.delete(root);
      container.remove();
    },
  };
}

before(async () => {
  process.env.VITE_DATA_MODE = "api";
  dom = new JSDOM("<!doctype html><html><body></body></html>", {
    url: "http://localhost/",
  });
  for (const [name, value] of Object.entries({
    window: dom.window,
    document: dom.window.document,
    navigator: dom.window.navigator,
    localStorage: dom.window.localStorage,
    HTMLElement: dom.window.HTMLElement,
    MutationObserver: dom.window.MutationObserver,
    Node: dom.window.Node,
    Event: dom.window.Event,
    MouseEvent: dom.window.MouseEvent,
    FormData: dom.window.FormData,
    IS_REACT_ACT_ENVIRONMENT: true,
  })) {
    installDomGlobal(name, value);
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
  Condition = await viteServer.ssrLoadModule("/src/components/booking/ConditionPhotos.jsx");
  ({ MemoryRouter } = await viteServer.ssrLoadModule("react-router-dom"));
  ({ default: apiClient, setAuthInterceptors } = await viteServer.ssrLoadModule("/src/api/client.js"));

  originalAdapter = apiClient.defaults.adapter;
  dom.window.URL.createObjectURL = () => "blob:condition-test";
  dom.window.URL.revokeObjectURL = () => {};
});

beforeEach(() => {
  localStorage.clear();
  requests.length = 0;
  setAuthInterceptors();
  apiClient.defaults.adapter = (config) => {
    const request = {
      ...deferred(),
      config,
      claimed: false,
    };
    requests.push(request);
    return request.promise;
  };
});

afterEach(async () => {
  for (const root of mountedRoots) {
    await act(async () => {
      root.unmount();
    });
  }
  mountedRoots.clear();
  document.body.replaceChildren();
  apiClient.defaults.adapter = originalAdapter;
  setAuthInterceptors();
});

after(async () => {
  await viteServer?.close();
  for (const [name, descriptor] of globalDescriptors) {
    if (descriptor) {
      Object.defineProperty(globalThis, name, descriptor);
    } else {
      delete globalThis[name];
    }
  }
});


const set = (extra = {}) => ({
  kind: "HANDOVER", revision: 1, takenAt: "2026-10-26T02:00:00Z", branchId: "dn", takenBy: null,
  note: "Trầy cửa sau phải", slots: ["FRONT", "BACK", "LEFT", "RIGHT", "INTERIOR", "DASHBOARD"], response: null, previous: [], ...extra,
});
const condition = (extra = {}) => ({ required: true, awaitingResponse: false, pending: null, handover: null, returned: null, vehicle: null, ...extra });
const wrap = (element) => createElement(AuthProvider, null, createElement(MemoryRouter, null, element));
const text = () => document.body.textContent;
const button = (label) => [...document.querySelectorAll("button")].find((b) => b.textContent.trim() === label);
const imageRequests = (prefix) => requests.filter((r) => r.config.url.startsWith(prefix) && r.config.responseType === "blob");

test("DOM: a guest sees a sign-in link instead of the condition photos and no request is sent", async () => {
  const { unmount } = await mount(wrap(createElement(Condition.VehicleConditionPanel, { vehicleId: "v1", branchName: () => "Đà Nẵng" })));
  assert.ok(document.querySelector('[data-testid="condition-login"] a[href="/login"]'));
  assert.equal(requests.some((r) => r.config.url.includes("/condition")), false);
  await unmount();
});

test("DOM: a signed-in user sees the car's latest set with its six photos, note and branch", async () => {
  localStorage.setItem("kdrive.jwt", "token-user");
  localStorage.setItem("kdrive.user", JSON.stringify({ id: "u1", role: "USER", fullName: "Khách", email: "u@test" }));
  const { unmount } = await mount(wrap(createElement(Condition.VehicleConditionPanel, { vehicleId: "v1", branchName: () => "Đà Nẵng" })));
  for (const r of requests.filter((x) => !x.claimed && !x.config.url.includes("/condition"))) { r.claimed = true; await act(async () => fulfill(r, { id: "u1", role: "USER", fullName: "Khách", email: "u@test" })); }
  await act(async () => fulfill(takeRequest("/vehicles/v1/condition"), { current: set({ kind: "VEHICLE", revision: undefined, note: "Xước nhẹ cản trước" }) }));
  assert.ok(text().includes("Xước nhẹ cản trước"));
  assert.ok(text().includes("Ảnh kiểm tra tại chi nhánh"));
  assert.ok(text().includes("Đà Nẵng"));
  assert.deepEqual(imageRequests("/vehicles/v1/condition/").map((r) => r.config.url).sort(),
    ["BACK", "DASHBOARD", "FRONT", "INTERIOR", "LEFT", "RIGHT"].map((s) => `/vehicles/v1/condition/${s}`));
  for (const r of imageRequests("/vehicles/v1/condition/")) await act(async () => fulfill(r, new dom.window.Blob(["x"])));
  assert.equal(document.querySelectorAll('img[alt^="Ảnh hiện trạng"]').length, 6);
  assert.ok(document.querySelector('img[alt="Ảnh hiện trạng: Đồng hồ km/xăng"]'));
  await unmount();
});

test("DOM: the customer must answer the latest set; a difference needs a note and is sent with the revision", async () => {
  const booking = { id: "b1", status: "CONFIRMED", version: 3 };
  const onChanged = { count: 0 };
  const { unmount } = await mount(wrap(createElement(Condition.BookingConditionPanel, { booking, role: "USER", onChanged: () => { onChanged.count += 1; } })));
  await act(async () => fulfill(takeRequest("/bookings/b1/condition?v=3"), condition({ awaitingResponse: true, pending: set({ revision: 2 }) })));
  assert.ok(text().includes("Chi nhánh chỉ giao xe sau khi bạn phản hồi"));
  assert.ok(text().includes("Lần chụp 2"));
  assert.equal(button("Gửi phản hồi").disabled, true, "nothing chosen yet");
  await act(async () => document.querySelector('input[value="no"]').click());
  const note = document.querySelector('form[aria-label="Xác nhận hiện trạng xe"] textarea');
  assert.ok(note.required, "a difference needs a note");
  await act(async () => changeValue(note, "Vết trầy ở cửa trước"));
  await act(async () => button("Gửi phản hồi").click());
  const sent = takeRequest("/bookings/b1/condition-response");
  assert.equal(sent.config.method, "post");
  assert.deepEqual(JSON.parse(sent.config.data), { revision: 2, agreed: false, note: "Vết trầy ở cửa trước" });
  assert.equal(button("Gửi phản hồi").disabled, true, "no second answer while one is running");
  await act(async () => fulfill(sent, {}));
  assert.equal(onChanged.count, 1, "the booking reloads (its version changed)");
  await unmount();
});

test("DOM: a refused answer shows the server message and an agreement sends no note", async () => {
  const booking = { id: "b2", status: "CONFIRMED", version: 1 };
  const { unmount } = await mount(wrap(createElement(Condition.BookingConditionPanel, { booking, role: "USER" })));
  await act(async () => fulfill(takeRequest("/bookings/b2/condition?v=1"), condition({ awaitingResponse: true, pending: set() })));
  await act(async () => document.querySelector('input[value="yes"]').click());
  assert.equal(document.querySelector('form[aria-label="Xác nhận hiện trạng xe"] textarea'), null);
  await act(async () => button("Gửi phản hồi").click());
  const sent = takeRequest("/bookings/b2/condition-response");
  assert.deepEqual(JSON.parse(sent.config.data), { revision: 1, agreed: true, note: null });
  await act(async () => rejectWithStatus(sent, 409, { message: "Ảnh hiện trạng vừa được chụp lại. Vui lòng xem ảnh mới rồi phản hồi." }));
  assert.ok(text().includes("Ảnh hiện trạng vừa được chụp lại."));
  await unmount();
});

test("DOM: pickup Staff see the customer has not answered and upload six photos in one request", async () => {
  const booking = { id: "b3", status: "CONFIRMED", version: 5 };
  const { unmount } = await mount(wrap(createElement(Condition.BookingConditionPanel, { booking, role: "STAFF" })));
  await act(async () => fulfill(takeRequest("/bookings/b3/condition?v=5"), condition({ pending: set({ takenBy: "Staff Đà Nẵng" }), awaitingResponse: true })));
  assert.ok(document.querySelector('[data-testid="condition-awaiting"]'));
  assert.ok(text().includes("Staff Đà Nẵng"));
  assert.equal(document.querySelector('form[aria-label="Xác nhận hiện trạng xe"]'), null, "Staff cannot answer for the customer");
  const form = document.querySelector('form[aria-label="Chụp lại ảnh trước khi giao"]');
  const inputs = [...form.querySelectorAll('input[type="file"]')];
  assert.deepEqual(inputs.map((i) => i.name), ["front", "back", "left", "right", "interior", "dashboard"]);
  assert.ok(inputs.every((i) => i.required && i.accept === "image/jpeg,image/png"));
  await act(async () => form.requestSubmit());
  assert.equal(requests.some((r) => r.config.url === "/bookings/b3/condition-photos"), false, "the browser blocks a form without six photos");
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  const upload = takeRequest("/bookings/b3/condition-photos");
  assert.equal(upload.config.method, "post");
  assert.notEqual(typeof upload.config.data, "string", "multipart, not JSON");
  await act(async () => rejectWithStatus(upload, 409, { message: "Xe chưa có mặt tại chi nhánh nhận; chụp ảnh khi xe sẵn sàng giao." }));
  assert.ok(text().includes("Xe chưa có mặt tại chi nhánh nhận"));
  await unmount();
});

test("DOM: a finished booking shows the handover and return copies with the answer, and no upload form", async () => {
  const booking = { id: "b4", status: "COMPLETED", version: 9 };
  const { unmount } = await mount(wrap(createElement(Condition.BookingConditionPanel, { booking, role: "USER" })));
  await act(async () => fulfill(takeRequest("/bookings/b4/condition?v=9"), condition({
    pending: set({ kind: "RETURN", revision: 3 }),
    handover: set({ revision: 2, response: { revision: 2, agreed: false, note: "Vết trầy cửa trước", at: "2026-10-26T02:30:00Z" } }),
    returned: set({ kind: "RETURN", revision: 3, note: "Xước cản sau khi trả" }),
  })));
  assert.ok(text().includes("Ảnh lúc giao xe"));
  assert.ok(text().includes("Khách báo khác biệt"));
  assert.ok(text().includes("Xước cản sau khi trả"));
  assert.equal(document.querySelectorAll('input[type="file"]').length, 0);
  assert.ok(imageRequests("/bookings/b4/condition/handover/").length === 6);
  assert.ok(imageRequests("/bookings/b4/condition/return/").length === 6);
  assert.equal(imageRequests("/bookings/b4/condition/pending/").length, 0, "the pending copy equals the return record");
  await unmount();
});

test("DOM: the fleet card opens the six-photo form for that car and closes it after saving", async () => {
  const { unmount } = await mount(wrap(createElement(Condition.FleetConditionUpload, { vehicle: { id: "v9", name: "Toyota Vios" } })));
  await act(async () => button("Chụp ảnh hiện trạng").click());
  const form = document.querySelector('form[aria-label="Ảnh hiện trạng Toyota Vios"]');
  assert.equal(form.querySelectorAll('input[type="file"]').length, 6);
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  await act(async () => fulfill(takeRequest("/vehicles/v9/condition"), { current: set({ kind: "VEHICLE" }) }));
  assert.equal(document.querySelector("form"), null);
  assert.ok(text().includes("Đã lưu ảnh hiện trạng của Toyota Vios."));
  await unmount();
});
