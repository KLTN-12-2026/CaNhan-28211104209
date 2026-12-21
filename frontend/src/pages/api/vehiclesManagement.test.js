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
let ApiVehiclesAdminPage;
let createRoot;

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}

function take(url, method = "get") {
  const request = requests.find((item) => !item.claimed && item.config.url === url &&
    (item.config.method || "get").toLowerCase() === method);
  assert.ok(request, `expected ${method.toUpperCase()} ${url}; seen: ${requests.map((item) => `${item.config.method} ${item.config.url}`).join(", ")}; dom: ${document.body.textContent}`);
  request.claimed = true;
  return request;
}

function resolve(request, data, status = 200) {
  request.resolve({ config: request.config, data, headers: {}, status, statusText: "OK" });
}

function reject(request, status, data = { message: "Máy chủ từ chối yêu cầu." }) {
  request.reject(new AxiosError(
    `Request failed with status code ${status}`,
    "ERR_BAD_REQUEST",
    request.config,
    undefined,
    { config: request.config, data, headers: {}, status, statusText: "Conflict" },
  ));
}

async function mount(props = {}) {
  const container = document.createElement("div");
  document.body.append(container);
  const root = createRoot(container);
  roots.add(root);
  await act(async () => root.render(createElement(ApiVehiclesAdminPage, props)));
  return container;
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
  ({ ApiVehiclesAdminPage } = await viteServer.ssrLoadModule("/src/pages/api/ApiManagementScreens.jsx"));
  ({ default: apiClient } = await viteServer.ssrLoadModule("/src/api/client.js"));
});

const vehicle = { brandId: "brand", categoryId: "category", id: "new", name: "Xe mới", plate: "TEST-01", seats: 5, transmission: "AUTO", currentBranchId: "long-branch-id", homeBranchId: "long-branch-id", dailyPrice: 500000, status: "ACTIVE", version: 4 };
async function loaded(customVehicles = [vehicle], customBranches = [{ id: "long-branch-id", name: "Chi nhánh thử nghiệm", status: "ACTIVE" }], props = {}) {
  resetRequests();
  const container = await mount(props);
  await act(async () => {
    resolve(take("/vehicles"), customVehicles);
    resolve(take("/vehicles/catalog"), { brands: [{ id: "brand", name: "Hãng thử" }], categories: [{ id: "category", name: "Loại thử" }], amenities: [{ id: "am1", name: "Bluetooth" }] });
    resolve(take("/branches"), customBranches);
    if (props.fleet) {
      resolve(take("/me/branches"), ["long-branch-id"]);
    }
  });
  return container;
}
function button(container, name) { return [...container.querySelectorAll("button")].find((item) => item.textContent.trim() === name); }
function setInputValue(input, value) {
  const prototype = Object.getPrototypeOf(input);
  const descriptor = Object.getOwnPropertyDescriptor(prototype, "value");
  if (descriptor?.set) {
    descriptor.set.call(input, value);
  } else {
    input.value = value;
  }
  input.dispatchEvent(new dom.window.Event("input", { bubbles: true }));
  input.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
}
function setSelectValue(select, value) {
  select.value = value;
  select.dispatchEvent(new dom.window.Event("change", { bubbles: true }));
}

test("vehicle delete cancel sends no request; actions share a separate bottom row", async () => {
  const container = await loaded();
  const article = container.querySelector("article");
  const actions = article.lastElementChild;
  assert.equal(button(container, "Xóa xe").parentElement, actions);
  assert.equal(button(container, "Chỉnh sửa").parentElement, actions);
  assert.match(article.textContent, /Chi nhánh thử nghiệm/);
  await act(async () => button(container, "Xóa xe").click());
  assert.match(container.querySelector('[role="dialog"]').textContent, /Xe mới \(TEST-01\)/);
  await act(async () => button(container, "Hủy").click());
  assert.equal(requests.filter((item) => item.config.method === "delete").length, 0);
  await unmountAll();
});

test("confirmed delete uses current version, blocks controls while pending and reloads after success", async () => {
  const container = await loaded();
  await act(async () => { button(container, "Xóa xe").click(); button(container, "Xóa xe").click(); });
  assert.equal(requests.filter(item => item.config.method === "delete").length, 0);
  await act(async () => { button(container, "Xác nhận").click(); });
  assert.equal(requests.filter((item) => item.config.method === "delete").length, 1);
  const request = take("/admin/vehicles/new", "delete");
  assert.deepEqual(request.config.params, { version: 4 });
  assert.equal(button(container, "Xóa xe").disabled, true);
  assert.equal(button(container, "Chỉnh sửa").disabled, true);
  assert.doesNotMatch(container.textContent, /Đã xóa xe/);
  await act(async () => resolve(request, null, 204));
  const reload = take("/vehicles");
  await act(async () => resolve(reload, []));
  assert.match(container.textContent, /Đã xóa xe Xe mới/);
  assert.equal(container.querySelectorAll("article").length, 0);
  await unmountAll();
});

test("history or stale conflict keeps vehicle and displays server message without success", async () => {
  const container = await loaded();
  await act(async () => button(container, "Xóa xe").click());
  await act(async () => button(container, "Xác nhận").click());
  await act(async () => reject(take("/admin/vehicles/new", "delete"), 409, { message: "Xe đã có đơn thuê. Hãy dùng Ngừng khai thác." }));
  assert.match(container.querySelector('[role="alert"]').textContent, /Ngừng khai thác/);
  assert.equal(container.querySelectorAll("article").length, 1);
  assert.doesNotMatch(container.textContent, /Đã xóa xe/);
  assert.equal(button(container, "Xóa xe").disabled, false);
  await unmountAll();
});

test("P0-2: create201 transitions to edit mode, requests image and amenity without list search, tabs keep draft", async () => {
  const container = await loaded([]);
  assert.match(container.textContent, /Thêm xe/);
  assert.equal(container.querySelector('[role="tablist"]'), null);

  const inputs = container.querySelectorAll("form input");
  const nameInput = inputs[0];
  const plateInput = inputs[1];
  const seatsInput = inputs[2];
  const priceInput = inputs[3];

  await act(async () => {
    setInputValue(nameInput, "Xe Vừa Tạo");
    setInputValue(plateInput, "51F-99999");
    setInputValue(seatsInput, "7");
    setInputValue(priceInput, "750000");
  });

  await act(async () => { const selects = container.querySelectorAll("form select"); setSelectValue(selects[0], "brand"); setSelectValue(selects[1], "category"); });
  const createBtn = button(container, "Tạo xe");
  assert.ok(createBtn);
  await act(async () => container.querySelector('input[type="checkbox"]').click());
  await act(async () => createBtn.click());

  const postReq = take("/admin/vehicles", "post");
  const sentData = typeof postReq.config.data === "string" ? JSON.parse(postReq.config.data) : postReq.config.data;
  assert.equal(sentData.name, "Xe Vừa Tạo");
  assert.equal(sentData.plate, "51F-99999");
  assert.equal(sentData.seats, 7);
  assert.equal(sentData.dailyPrice, 750000);

  const createdVehicle = {
    id: "veh-created-99",
    name: "Xe Vừa Tạo",
    plate: "51F-99999",
    seats: 7,
    transmission: "AUTO",
    currentBranchId: "long-branch-id",
    homeBranchId: "long-branch-id",
    dailyPrice: 750000,
    status: "ACTIVE",
    version: 1,
  };

  await act(async () => {
    resolve(postReq, createdVehicle, 201);
  });
  const reloadReq = take("/vehicles");
  await act(async () => {
    resolve(reloadReq, [createdVehicle]);
  });

  assert.match(container.textContent, /Đã tạo xe Xe Vừa Tạo/);
  const tablist = container.querySelector('[role="tablist"]');
  assert.ok(tablist, "Phải hiển thị tablist sau khi tạo xe thành công");

  const imgReq = take("/admin/vehicles/veh-created-99/images");
  assert.ok(imgReq);
  await act(async () => resolve(imgReq, { images: [], revision: "rev-img-1" }));

  const amReq = take("/admin/vehicles/veh-created-99/amenities");
  assert.ok(amReq);
  await act(async () => resolve(amReq, { amenities: [], revision: "rev-am-1" }));

  const tabButtons = [...tablist.querySelectorAll("button")];
  const infoTab = tabButtons.find(b => b.textContent.includes("Thông tin xe"));
  const imagesTab = tabButtons.find(b => b.textContent.includes("Hình ảnh"));
  const amenitiesTab = tabButtons.find(b => b.textContent.includes("Tiện nghi"));
  assert.ok(infoTab && imagesTab && amenitiesTab);

  await act(async () => infoTab.click());
  assert.match(container.textContent, /Cập nhật xe: Xe Vừa Tạo \(51F-99999\)/);
  const descTextarea = container.querySelector("form textarea");
  await act(async () => {
    setInputValue(descTextarea, "Draft mô tả xe mới");
  });

  await act(async () => amenitiesTab.click());
  await act(async () => infoTab.click());
  assert.equal(descTextarea.value, "Draft mô tả xe mới");

  const cancelBtn = button(container, "Hủy");
  assert.ok(cancelBtn);
  await act(async () => cancelBtn.click());
  assert.match(container.textContent, /Thêm xe/);
  assert.equal(container.querySelector('[role="tablist"]'), null);

  await unmountAll();
});

test("P0-2: create400/409/500 does not fake success and does not open image/amenity editor", async () => {
  const container = await loaded([]);
  const inputs = container.querySelectorAll("form input");
  await act(async () => {
    setInputValue(inputs[0], "Xe Lỗi");
    setInputValue(inputs[1], "51F-00000");
    setInputValue(inputs[2], "5");
    setInputValue(inputs[3], "500000");
  });

  await act(async () => { const selects = container.querySelectorAll("form select"); setSelectValue(selects[0], "brand"); setSelectValue(selects[1], "category"); });
  await act(async () => container.querySelector('input[type="checkbox"]').click());
  await act(async () => button(container, "Tạo xe").click());
  const postReq = take("/admin/vehicles", "post");
  await act(async () => reject(postReq, 400, { message: "Biển số xe đã được đăng ký" }));

  assert.match(container.querySelector('[role="alert"]').textContent, /Biển số xe đã được đăng ký/);
  assert.doesNotMatch(container.textContent, /Đã tạo xe/);
  assert.equal(container.querySelector('[role="tablist"]'), null);
  assert.equal(requests.filter(r => r.config.url.includes("images") || r.config.url.includes("amenities")).length, 0);

  await unmountAll();
});

test("P0-3: Admin filter and pagination: query, inactive branch, status, and reset/clamp", async () => {
  const manyVehicles = Array.from({ length: 45 }, (_, i) => ({
    id: `veh-${String(i + 1).padStart(2, "0")}`,
    name: `Car ${i + 1}`,
    plate: `51A-${String(10000 + i)}`,
    seats: 5,
    transmission: "AUTO",
    currentBranchId: i < 25 ? "branch-active" : "branch-inactive",
    homeBranchId: "branch-active",
    dailyPrice: (i + 1) * 100000,
    status: i < 25 ? "ACTIVE" : i < 40 ? "INACTIVE" : "MAINTENANCE",
    version: 1,
  }));

  const customBranches = [
    { id: "branch-active", name: "Chi nhánh Đang Mở", status: "ACTIVE" },
    { id: "branch-inactive", name: "Chi nhánh Đã Đóng", status: "INACTIVE" },
  ];

  const container = await loaded(manyVehicles, customBranches);

  assert.match(container.textContent, /Hiển thị 20\/45 xe · Trang 1\/3/);
  assert.equal(container.querySelectorAll("article").length, 20);

  const nextBtn = button(container, "Trang sau");
  const prevBtn = button(container, "Trang trước");
  assert.equal(prevBtn.disabled, true);
  assert.equal(nextBtn.disabled, false);

  await act(async () => nextBtn.click());
  assert.match(container.textContent, /Hiển thị 20\/45 xe · Trang 2\/3/);
  assert.match(container.querySelectorAll("article")[0].textContent, /Car 21/);

  await act(async () => nextBtn.click());
  assert.match(container.textContent, /Hiển thị 5\/45 xe · Trang 3\/3/);
  assert.equal(nextBtn.disabled, true);

  const filterPanel = container.querySelector('[aria-label="Bộ lọc quản lý xe"]');
  assert.ok(filterPanel);
  const branchSelect = filterPanel.querySelectorAll("select")[0];
  assert.ok(branchSelect);
  assert.match(branchSelect.textContent, /Chi nhánh Đã Đóng \(Ngừng nhận đơn\)/);

  await act(async () => setSelectValue(branchSelect, "branch-inactive"));
  assert.match(container.textContent, /Hiển thị 20\/20 xe · Trang 1\/1/);
  assert.equal(container.querySelectorAll("article").length, 20);

  const statusSelect = filterPanel.querySelectorAll("select")[1];
  await act(async () => setSelectValue(statusSelect, "MAINTENANCE"));
  assert.match(container.textContent, /Hiển thị 5\/5 xe · Trang 1\/1/);
  assert.equal(container.querySelectorAll("article").length, 5);

  const searchInput = filterPanel.querySelector("input");
  await act(async () => setInputValue(searchInput, "51a-10042"));
  assert.match(container.textContent, /Hiển thị 1\/1 xe · Trang 1\/1/);
  assert.match(container.querySelectorAll("article")[0].textContent, /Car 43/);

  await act(async () => setInputValue(searchInput, "khong-khop"));
  assert.match(container.textContent, /Không có xe phù hợp/);

  await unmountAll();
});

test("P0-3: Staff fleet view omits admin filters, create/edit forms, and image/amenity editors", async () => {
  const container = await loaded([vehicle], [{ id: "long-branch-id", name: "Chi nhánh", status: "ACTIVE" }], { fleet: true });
  assert.match(container.textContent, /Tình trạng đội xe/);
  assert.equal(container.querySelector('[aria-label="Bộ lọc quản lý xe"]'), null);
  assert.equal(button(container, "Chỉnh sửa"), undefined);
  assert.equal(button(container, "Xóa xe"), undefined);
  assert.equal(button(container, "Tạo xe"), undefined);
  assert.equal(container.querySelector('[role="tablist"]'), null);
  assert.ok(button(container, "Bảo trì"));

  await unmountAll();
});

after(async () => {
  await viteServer?.close();
  for (const [name, descriptor] of globals) {
    if (descriptor) Object.defineProperty(globalThis, name, descriptor);
    else delete globalThis[name];
  }
  dom?.window.close();
});


test("registration facts require attestation on create and are disabled on edit", async () => {
  const container = await loaded();
  const checkbox = container.querySelector('input[type="checkbox"]');
  assert.ok(checkbox); assert.equal(checkbox.required, true);
  assert.match(container.textContent, /Đã đối chiếu thông số với giấy đăng ký xe/);
  await act(async () => button(container, "Chỉnh sửa").click());
  const form = container.querySelector("form");
  for (const label of ["Biển số", "Hãng xe", "Loại xe", "Số chỗ", "Hộp số"]) {
    const field = [...form.querySelectorAll("label")].find(item => item.textContent.includes(label));
    assert.ok(field.querySelector("input, select").disabled, label);
  }
  assert.match(container.textContent, /Theo giấy đăng ký xe/);
  assert.ok(button(container, "Đính chính"));
  await unmountAll();
});


function correctionForm(container) { return container.querySelector('form[aria-label="Đính chính thông số xe"]'); }
async function openCorrection(container) {
  await act(async () => button(container, "Chỉnh sửa").click());
  await act(async () => button(container, "Đính chính").click());
  await act(async () => resolve(take("/admin/vehicles/new/spec-corrections"), []));
  const form = correctionForm(container);
  await act(async () => {
    setInputValue(form.querySelector('input[type="number"]'), "7");
    setInputValue(form.querySelector("textarea"), "Đối chiếu bản gốc");
  });
  return form;
}

test("correction requires confirmation, cancellation sends no request, success refreshes specs/version/history", async () => {
  const container = await loaded();
  await openCorrection(container);
  await act(async () => button(container, "Lưu đính chính").click());
  assert.equal(requests.filter(item => item.config.method === "post").length, 0);
  const dialog = container.querySelector('[role="dialog"]');
  assert.match(dialog.textContent, /Đối chiếu bản gốc/);
  await act(async () => button(dialog, "Hủy").click());
  assert.equal(requests.filter(item => item.config.method === "post").length, 0);
  await act(async () => button(container, "Lưu đính chính").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const request = take("/admin/vehicles/new/spec-correction", "post");
  const payload = JSON.parse(request.config.data);
  assert.deepEqual(payload, { plate: "TEST-01", brandId: "brand", categoryId: "category", seats: 7, transmission: "AUTO", reason: "Đối chiếu bản gốc", expectedVersion: 4 });
  assert.equal(button(container, "Chỉnh sửa").disabled, true);
  const updated = { ...vehicle, seats: 7, version: 5 };
  await act(async () => resolve(request, updated));
  await act(async () => resolve(take("/vehicles"), [updated]));
  const historyRequests = requests.filter(item => !item.claimed && item.config.url === "/admin/vehicles/new/spec-corrections");
  assert.ok(historyRequests.length);
  await act(async () => { for (const r of historyRequests) { r.claimed = true; resolve(r, [{ at: "2026-12-20T03:00:00Z", actorId: "admin", actorName: "Quản trị viên", reason: payload.reason, before: { ...vehicle, brandId: "old-brand" }, after: updated }]); } });
  assert.match(container.textContent, /Đã đính chính thông số xe/);
  const history = container.querySelector('[aria-label="Lịch sử đính chính"]');
  assert.match(history.textContent, /Quản trị viên/);
  assert.match(history.textContent, /10:00:00/);
  assert.match(history.textContent, /Số chỗ: 5 → 7/);
  assert.match(history.textContent, /Hãng xe: old-brand → Hãng thử/);
  await act(async () => button(container, "Thông tin xe").click());
  const info = container.querySelector("form");
  assert.equal(info.querySelector('input[type="number"]').value, "7");
  await act(async () => button(container, "Lưu thay đổi").click());
  assert.equal(JSON.parse(take("/admin/vehicles/new", "put").config.data).version, 5);
  await unmountAll();
});

test("correction blank reason and server conflict preserve draft and never show success", async () => {
  const container = await loaded();
  const form = await openCorrection(container);
  await act(async () => setInputValue(form.querySelector("textarea"), "   "));
  await act(async () => button(container, "Lưu đính chính").click());
  assert.equal(requests.filter(item => item.config.method === "post").length, 0);
  assert.match(container.textContent, /Vui lòng ghi lý do/);
  await act(async () => setInputValue(form.querySelector("textarea"), "Kiểm tra giấy tờ"));
  await act(async () => button(container, "Lưu đính chính").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  await act(async () => reject(take("/admin/vehicles/new/spec-correction", "post"), 409, { message: "Xe còn đơn chưa kết thúc nên chưa thể đính chính thông số." }));
  assert.match(container.textContent, /Xe còn đơn chưa kết thúc/);
  assert.doesNotMatch(container.textContent, /Đã đính chính/);
  assert.equal(correctionForm(container).querySelector("textarea").value, "Kiểm tra giấy tờ");
  assert.equal(correctionForm(container).querySelector('input[type="number"]').value, "7");
  assert.equal(button(container, "Chỉnh sửa").disabled, false);
  await unmountAll();
});

// NV6 (21/12/2026): Admin records a move to another active branch with a reason; history shows from → to.
const transferBranches = [
  { id: "long-branch-id", name: "Chi nhánh thử nghiệm", status: "ACTIVE" },
  { id: "hn", name: "Hà Nội thử", status: "ACTIVE" },
  { id: "closed", name: "Chi nhánh đóng", status: "INACTIVE" },
];
function transferForm(container) { return container.querySelector('form[aria-label="Điều chuyển xe"]'); }
async function openTransfer(container) {
  await act(async () => button(container, "Chỉnh sửa").click());
  await act(async () => button(container, "Điều chuyển").click());
  await act(async () => resolve(take("/admin/vehicles/new/transfers"), []));
  return transferForm(container);
}

test("NV6: transfer offers only other active branches, confirms, sends version and reason, refreshes branch and history", async () => {
  const container = await loaded([vehicle], transferBranches);
  const form = await openTransfer(container);
  assert.match(form.textContent, /Chi nhánh hiện tại: Chi nhánh thử nghiệm/);
  assert.deepEqual([...form.querySelectorAll("select option")].map((option) => option.value), ["", "hn"]);
  assert.match(container.querySelector('[aria-label="Lịch sử điều chuyển"]').textContent, /Chưa có điều chuyển/);
  await act(async () => { setSelectValue(form.querySelector("select"), "hn"); setInputValue(form.querySelector("textarea"), "  Cân đối xe  "); });
  await act(async () => button(container, "Lưu điều chuyển").click());
  const dialog = container.querySelector('[role="dialog"]');
  assert.match(dialog.textContent, /từ Chi nhánh thử nghiệm tới Hà Nội thử/);
  await act(async () => button(dialog, "Hủy").click());
  assert.equal(requests.filter((item) => item.config.method === "post").length, 0);
  await act(async () => button(container, "Lưu điều chuyển").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const request = take("/admin/vehicles/new/transfer", "post");
  assert.deepEqual(JSON.parse(request.config.data), { toBranchId: "hn", reason: "Cân đối xe", expectedVersion: 4 });
  assert.equal(button(container, "Đang xử lý...").disabled, true, "no second transfer while one is running");
  assert.equal(button(container, "Chỉnh sửa").disabled, true);
  const updated = { ...vehicle, currentBranchId: "hn", version: 5 };
  await act(async () => resolve(request, updated));
  await act(async () => resolve(take("/vehicles"), [updated]));
  const historyRequests = requests.filter((item) => !item.claimed && item.config.url === "/admin/vehicles/new/transfers");
  assert.ok(historyRequests.length);
  await act(async () => { for (const r of historyRequests) { r.claimed = true; resolve(r, [{ at: "2026-12-21T03:00:00Z", actorId: "admin", actorName: "Quản trị viên", reason: "Cân đối xe", fromBranchId: "long-branch-id", toBranchId: "hn" }]); } });
  assert.match(container.textContent, /Đã ghi nhận điều chuyển xe/);
  const history = container.querySelector('[aria-label="Lịch sử điều chuyển"]');
  assert.match(history.textContent, /Quản trị viên/);
  assert.match(history.textContent, /Chi nhánh thử nghiệm → Hà Nội thử/);
  assert.match(transferForm(container).textContent, /Chi nhánh hiện tại: Hà Nội thử/);
  assert.deepEqual([...transferForm(container).querySelectorAll("select option")].map((option) => option.value), ["", "long-branch-id"]);
  await unmountAll();
});

test("NV6: missing target or reason sends nothing; a refused transfer keeps the draft and shows the server message", async () => {
  const container = await loaded([vehicle], transferBranches);
  const form = await openTransfer(container);
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  assert.match(container.textContent, /Vui lòng chọn chi nhánh đích/);
  await act(async () => { setSelectValue(form.querySelector("select"), "hn"); setInputValue(form.querySelector("textarea"), "   "); });
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  assert.match(container.textContent, /Vui lòng ghi lý do điều chuyển/);
  assert.equal(requests.filter((item) => item.config.method === "post").length, 0);
  await act(async () => setInputValue(form.querySelector("textarea"), "Cân đối xe"));
  await act(async () => button(container, "Lưu điều chuyển").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const message = "Xe còn đơn đang giữ lịch (đang thuê, đã xác nhận, đang giữ chỗ hoặc còn ngày giữ sau trả sớm) nên chưa thể điều chuyển.";
  await act(async () => reject(take("/admin/vehicles/new/transfer", "post"), 409, { message }));
  assert.match(container.textContent, /Xe còn đơn đang giữ lịch/);
  assert.doesNotMatch(container.textContent, /Đã ghi nhận điều chuyển/);
  assert.equal(transferForm(container).querySelector("textarea").value, "Cân đối xe");
  assert.equal(transferForm(container).querySelector("select").value, "hn");
  assert.equal(button(container, "Lưu điều chuyển").disabled, false);
  await unmountAll();
});

test("NV6: Staff fleet view has no transfer tab", async () => {
  const container = await loaded([vehicle], transferBranches, { fleet: true });
  assert.equal(button(container, "Điều chuyển"), undefined);
  assert.equal(transferForm(container), null);
  await unmountAll();
});

// NV7 (21/12/2026): Admin enters inspection/insurance expiry; the page lists cars missing, expired or expiring within 30 days.
const documentRows = [
  { id: "new", name: "Xe mới", plate: "TEST-01", state: "MISSING", inspectionExpiresOn: null, insuranceExpiresOn: null, daysLeft: null },
  { id: "old", name: "Xe cũ", plate: "TEST-02", state: "EXPIRING", inspectionExpiresOn: "2027-01-05", insuranceExpiresOn: "2027-06-30", daysLeft: 15 },
  { id: "fine", name: "Xe tốt", plate: "TEST-03", state: "OK", inspectionExpiresOn: "2028-01-01", insuranceExpiresOn: "2028-01-01", daysLeft: 400 },
];
function documentsForm(container) { return container.querySelector('form[aria-label="Hạn giấy tờ xe"]'); }

test("NV7: overview lists only cars needing attention and opens the documents tab of the picked car", async () => {
  const container = await loaded();
  await act(async () => resolve(take("/admin/vehicles/documents"), documentRows));
  const overview = container.querySelector('[aria-label="Hạn đăng kiểm và bảo hiểm"]');
  assert.match(overview.textContent, /Xe mớiTEST-01Chưa nhập hạn/);
  assert.match(overview.textContent, /Sắp hết hạn \(≤ 30 ngày\)/);
  assert.match(overview.textContent, /Đăng kiểm 05\/01\/2027/);
  assert.doesNotMatch(overview.textContent, /Xe tốt/);
  await act(async () => [...overview.querySelectorAll("button")].find((item) => item.textContent === "Cập nhật hạn").click());
  const form = documentsForm(container);
  assert.ok(form, "documents tab opened");
  assert.match(form.textContent, /Trạng thái: Chưa nhập hạn/);
  assert.equal(form.querySelectorAll('input[type="date"]').length, 2);
  await unmountAll();
});

test("NV7: saving confirms, sends both dates with the version, and shows bookings the new dates no longer cover", async () => {
  const container = await loaded();
  await act(async () => resolve(take("/admin/vehicles/documents"), documentRows));
  await act(async () => button(container, "Chỉnh sửa").click());
  await act(async () => button(container, "Giấy tờ").click());
  let form = documentsForm(container);
  await act(async () => form.dispatchEvent(new dom.window.Event("submit", { bubbles: true, cancelable: true })));
  assert.match(container.textContent, /Vui lòng nhập đủ hạn đăng kiểm và hạn bảo hiểm/);
  const [inspection, insurance] = form.querySelectorAll('input[type="date"]');
  await act(async () => { setInputValue(inspection, "2026-12-30"); setInputValue(insurance, "2027-12-31"); });
  await act(async () => button(container, "Lưu hạn giấy tờ").click());
  const dialog = container.querySelector('[role="dialog"]');
  assert.match(dialog.textContent, /đăng kiểm đến 30\/12\/2026, bảo hiểm đến 31\/12\/2027/);
  await act(async () => button(dialog, "Hủy").click());
  assert.equal(requests.filter((item) => item.config.method === "put").length, 0);
  await act(async () => button(container, "Lưu hạn giấy tờ").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const request = take("/admin/vehicles/new/documents", "put");
  assert.deepEqual(JSON.parse(request.config.data), { inspectionExpiresOn: "2026-12-30", insuranceExpiresOn: "2027-12-31", expectedVersion: 4 });
  await act(async () => resolve(request, { vehicle: { ...vehicle, version: 5 }, affected: [
    { bookingId: "b-1", status: "CONFIRMED", startAt: "2027-01-01T17:00:00Z", endAt: "2027-01-03T16:59:59Z" }] }));
  assert.match(container.textContent, /Đã lưu hạn đăng kiểm và bảo hiểm/);
  const saved = { ...documentRows[0], state: "EXPIRING", inspectionExpiresOn: "2026-12-30", insuranceExpiresOn: "2027-12-31", daysLeft: 9 };
  await act(async () => { resolve(take("/admin/vehicles/documents"), [saved, ...documentRows.slice(1)]); resolve(take("/vehicles"), [{ ...vehicle, version: 5 }]); });
  form = documentsForm(container);
  assert.ok(form, "still on the documents tab after the list reloads");
  assert.match(form.textContent, /Trạng thái: Sắp hết hạn/);
  const affected = container.querySelector('[aria-label="Đơn bị ảnh hưởng bởi hạn giấy tờ"]');
  assert.match(affected.textContent, /Có 1 đơn trả xe sau hạn mới/);
  assert.match(affected.textContent, /Đơn b-1 · Đã xác nhận/);
  assert.equal(form.querySelectorAll('input[type="date"]')[0].value, "2026-12-30", "saved dates shown");
  await unmountAll();
});

test("NV7: a refused save keeps the dates and the server message; Staff fleet has no documents tab or overview", async () => {
  let container = await loaded();
  await act(async () => resolve(take("/admin/vehicles/documents"), documentRows));
  await act(async () => button(container, "Chỉnh sửa").click());
  await act(async () => button(container, "Giấy tờ").click());
  const form = documentsForm(container);
  const [inspection, insurance] = form.querySelectorAll('input[type="date"]');
  await act(async () => { setInputValue(inspection, "2027-01-01"); setInputValue(insurance, "2027-02-01"); });
  await act(async () => button(container, "Lưu hạn giấy tờ").click());
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  await act(async () => reject(take("/admin/vehicles/new/documents", "put"), 409, { message: "Xe đã thay đổi." }));
  assert.match(container.textContent, /Xe đã thay đổi/);
  assert.doesNotMatch(container.textContent, /Đã lưu hạn/);
  assert.equal(documentsForm(container).querySelectorAll('input[type="date"]')[0].value, "2027-01-01");
  await unmountAll();
  container = await loaded([vehicle], undefined, { fleet: true });
  assert.equal(button(container, "Giấy tờ"), undefined);
  assert.equal(container.querySelector('[aria-label="Hạn đăng kiểm và bảo hiểm"]'), null);
  assert.equal(requests.some((item) => item.config.url === "/admin/vehicles/documents"), false);
  await unmountAll();
});

// NV5 (21/12/2026): planned maintenance shows the affected bookings and confirms their exact list (revision).
const impactBookings = [
  { bookingId: "b-late", status: "PENDING", startAt: "2027-01-09T17:00:00Z", endAt: "2027-01-11T16:59:59Z", pickupBranchId: "long-branch-id", returnBranchId: "long-branch-id", holdExpiresAt: "2026-12-21T05:00:00Z" },
  { bookingId: "b-early", status: "CONFIRMED", startAt: "2027-01-01T17:00:00Z", endAt: "2027-01-03T16:59:59Z", pickupBranchId: "long-branch-id", returnBranchId: "long-branch-id", holdExpiresAt: null },
];
const fleetBranches = [{ id: "long-branch-id", name: "Chi nhánh", status: "ACTIVE" }];

test("NV5: Staff maintenance lists the affected bookings, cancel sends nothing, confirm sends the revision and shows the list", async () => {
  const container = await loaded([vehicle], fleetBranches, { fleet: true });
  await act(async () => button(container, "Bảo trì").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "rev-1", bookings: impactBookings }));
  let dialog = container.querySelector('[role="dialog"]');
  assert.match(dialog.textContent, /ảnh hưởng 2 đơn/);
  assert.match(dialog.textContent, /Đơn b-late · Đang giữ chỗ · 10\/01\/2027 – 11\/01\/2027/);
  assert.match(dialog.textContent, /Đơn b-early · Đã xác nhận/);
  assert.match(dialog.textContent, /không tự hủy/);
  await act(async () => button(dialog, "Hủy").click());
  assert.equal(requests.filter((item) => item.config.method === "patch").length, 0);
  assert.equal(button(container, "Bảo trì").disabled, false);

  await act(async () => button(container, "Bảo trì").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "rev-1", bookings: impactBookings }));
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const request = take("/vehicles/new/operation", "patch");
  assert.deepEqual(JSON.parse(request.config.data), { status: "MAINTENANCE", version: 4, impactRevision: "rev-1" });
  await act(async () => resolve(request, { ...vehicle, status: "MAINTENANCE", version: 5 }));
  await act(async () => resolve(take("/vehicles"), [{ ...vehicle, status: "MAINTENANCE", version: 5 }]));
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "MAINTENANCE", revision: "rev-1", bookings: impactBookings }));
  const panel = container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]');
  assert.ok(panel, "list shown after the car is locked");
  assert.match(panel.textContent, /đơn muộn nhất/);
  assert.match(panel.textContent, /Đơn b-late/);
  await act(async () => button(panel, "Đóng").click());
  assert.equal(container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]'), null);
  await act(async () => button(container, "Đơn bị ảnh hưởng").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "MAINTENANCE", revision: "rev-1", bookings: impactBookings }));
  // Reopening while the panel is open reads the list again (one trip cancelled meanwhile).
  await act(async () => button(container, "Đơn bị ảnh hưởng").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "MAINTENANCE", revision: "rev-2", bookings: impactBookings.slice(1) }));
  let shown = container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]');
  assert.doesNotMatch(shown.textContent, /b-late/, "no stale trip after reopening");
  await act(async () => button(shown, "Tải lại").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "MAINTENANCE", revision: "rev-3", bookings: [] }));
  assert.match(container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]').textContent, /Không có đơn nào cần xử lý/);
  // Back to service closes the panel.
  await act(async () => button(container, "Hoạt động").click());
  await act(async () => resolve(take("/vehicles/new/operation", "patch"), { ...vehicle, status: "ACTIVE", version: 6 }));
  assert.equal(container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]'), null);
  await unmountAll();
});

test("NV5: no affected booking needs no confirmation; a changed list is refused with the server message", async () => {
  let container = await loaded([vehicle], fleetBranches, { fleet: true });
  await act(async () => button(container, "Bảo trì").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "empty", bookings: [] }));
  assert.equal(container.querySelector('[role="dialog"]'), null);
  assert.deepEqual(JSON.parse(take("/vehicles/new/operation", "patch").config.data), { status: "MAINTENANCE", version: 4, impactRevision: "empty" });
  await unmountAll();

  container = await loaded([vehicle], fleetBranches, { fleet: true });
  await act(async () => button(container, "Bảo trì").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "rev-1", bookings: impactBookings }));
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const message = "Danh sách đơn bị ảnh hưởng đã thay đổi. Vui lòng xem lại danh sách trước khi chuyển xe sang bảo trì.";
  await act(async () => reject(take("/vehicles/new/operation", "patch"), 409, { message }));
  assert.match(container.textContent, /Danh sách đơn bị ảnh hưởng đã thay đổi/);
  assert.equal(container.querySelector('[aria-label="Đơn bị ảnh hưởng do xe bảo trì"]'), null);
  assert.equal(button(container, "Bảo trì").disabled, false);
  // Leaving maintenance needs no list.
  await unmountAll();
  container = await loaded([{ ...vehicle, status: "MAINTENANCE" }], fleetBranches, { fleet: true });
  await act(async () => button(container, "Hoạt động").click());
  assert.equal(requests.some((item) => item.config.url === "/vehicles/new/maintenance-impact"), false);
  assert.deepEqual(JSON.parse(take("/vehicles/new/operation", "patch").config.data), { status: "ACTIVE", version: 4, impactRevision: null });
  await unmountAll();
});

test("NV5: Admin edit to maintenance confirms the list and sends the revision as a query parameter", async () => {
  const container = await loaded();
  await act(async () => button(container, "Chỉnh sửa").click());
  const select = [...container.querySelectorAll("form select")].find((item) => [...item.options].some((option) => option.value === "INACTIVE"));
  await act(async () => setSelectValue(select, "MAINTENANCE"));
  await act(async () => button(container, "Lưu thay đổi").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "rev-9", bookings: impactBookings.slice(1) }));
  await act(async () => button(container.querySelector('[role="dialog"]'), "Hủy").click());
  assert.equal(requests.filter((item) => item.config.method === "put").length, 0);
  await act(async () => button(container, "Lưu thay đổi").click());
  await act(async () => resolve(take("/vehicles/new/maintenance-impact"), { vehicleId: "new", vehicleStatus: "ACTIVE", revision: "rev-9", bookings: impactBookings.slice(1) }));
  await act(async () => button(container.querySelector('[role="dialog"]'), "Xác nhận").click());
  const request = take("/admin/vehicles/new", "put");
  assert.deepEqual(request.config.params, { impactRevision: "rev-9" });
  assert.equal(JSON.parse(request.config.data).status, "MAINTENANCE");
  await unmountAll();
});
