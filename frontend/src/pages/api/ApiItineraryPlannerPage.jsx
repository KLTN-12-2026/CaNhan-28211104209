import { Fragment, useEffect, useRef, useState } from "react";
import { Link, useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { listActiveLocations, listAreaLocations, previewItinerary, saveItinerary } from "../../api/itineraries";
import { listBranches } from "../../api/rental";
import { Page, Field } from "../../components/common/PageKit";
import Tabs from "../../components/common/Tabs";
import TripRoutePanel from "../../components/ai/TripRoutePanel";
import { useAuth } from "../../context/AuthContext";
import { AUTO_START, AUTO_START_LABEL, LUNCH_OPTION_LABEL, MAX_MUST_VISIT, MUST, SKIP, autoStartLine, branchFields, canMarkMust, constraintFields, branchJourneyView, candidateSetLines, explanationView, lunchView, noPlanHint, planFinish, planStart, planSourceLabel, previewExplanation, previewHeading, previewOnlyMessage, startField, suggestionButtons, withoutChoice } from "../../utils/itineraryPreview";

function formatDateVn(isoDate) {
  if (!isoDate || typeof isoDate !== "string") return "";
  const parts = isoDate.split("-");
  if (parts.length === 3) {
    return `${parts[2]}/${parts[1]}/${parts[0]}`;
  }
  return isoDate;
}

function getVietnamDateStrings() {
  const formatter = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Ho_Chi_Minh",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  });
  const now = new Date();
  const todayStr = formatter.format(now);
  const tomorrowStr = formatter.format(new Date(now.getTime() + 86400000));
  const maxDate = new Date(now.getTime() + 90 * 24 * 60 * 60 * 1000);
  const maxDateStr = formatter.format(maxDate);
  return { todayStr, tomorrowStr, maxDateStr };
}

/**
 * C-ITIN-AREA: a link carrying ?tab=… (from the chat, or to the route tab) builds the page afresh with what it carries,
 * even when the page is already open; switching tabs by hand keeps the form.
 */
export default function ApiItineraryPlannerPage() {
  const location = useLocation();
  const linked = new URLSearchParams(location.search).has("tab");
  return <PlannerPage key={linked ? `link:${location.key}` : "page"} />;
}

function PlannerPage() {
  const { user } = useAuth();
  const pendingEmailVerification = user?.role === "USER" && user.emailVerified === false;
  const navigate = useNavigate();
  // P7b: the chat links here with ?tab=route&pickupBranchId=…&returnBranchId=… to open the trip route filled in.
  const [query] = useSearchParams();
  const routeLink = routeTabQuery(query);

  const [locations, setLocations] = useState([]);
  // Names come from every active location, not only the selectable ones: the backend explains the
  // locations it left out (e.g. missing duration), and those are exactly the ones not selectable here.
  const [namesById, setNamesById] = useState({});
  const [categories, setCategories] = useState([]);
  const [loadingLocations, setLoadingLocations] = useState(true);
  // C-ITIN-AREA: why the list is empty (NONE / NO_DATA), or the load error, for the chosen branch's area.
  const [locationsEmpty, setLocationsEmpty] = useState(null);
  const [locationError, setLocationError] = useState("");

  // Form criteria state tính theo múi giờ Việt Nam Asia/Ho_Chi_Minh (F05)
  const { todayStr, tomorrowStr, maxDateStr } = getVietnamDateStrings();
  // C-ITIN-CHAT2: the chat's "Mở Lập hành trình" button fills in what it read; anything malformed is ignored.
  const [planLink] = useState(() => planTabQuery(query, todayStr, maxDateStr));
  // C-ITIN-AREA: the linked start place applies to the first list that loads, never again after a branch change.
  const linkedStartRef = useRef(planLink?.startLocationId || "");

  const [tripDate, setTripDate] = useState(planLink?.tripDate || tomorrowStr);
  const [startTime, setStartTime] = useState(planLink?.startTime || "08:00");
  const [endTime, setEndTime] = useState(planLink?.endTime || "17:00");
  const [customTime, setCustomTime] = useState(Boolean(planLink?.startTime)
    && !TIME_PRESETS.some((p) => p.start === planLink.startTime && p.end === planLink.endTime));
  const [startLocationId, setStartLocationId] = useState("");
  const [preferredCategoryId, setPreferredCategoryId] = useState("");
  // P2-BRANCH: optional start branch, preview only (owner 04/12/2026).
  const [branches, setBranches] = useState([]);
  const [branchLoadError, setBranchLoadError] = useState(false);
  const [branchLoadAttempt, setBranchLoadAttempt] = useState(0);
  const [startBranchId, setStartBranchId] = useState(planLink?.startBranchId || "");
  // C-ITIN-AREA: the branch now chosen, for the branch-list answer that may arrive after the customer changed it.
  const chosenBranchRef = useRef(planLink?.startBranchId || "");
  const [returnToBranch, setReturnToBranch] = useState(Boolean(planLink?.startBranchId));
  const [lunchBreak, setLunchBreak] = useState(false);
  /** ITIN-Q-3A: per place "must" (Phải ghé) or "skip" (Bỏ qua); cleared with every new set of places. */
  const [placeChoice, setPlaceChoice] = useState({});

  // Result & UI state
  const [previewResult, setPreviewResult] = useState(null);
  const [busy, setBusy] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saveTitle, setSaveTitle] = useState("");
  const [saveSuccessId, setSaveSuccessId] = useState("");
  const [error, setError] = useState("");

  const generationRef = useRef(0);
  const previewAbortRef = useRef(null);
  const saveAbortRef = useRef(null);

  // Khi thay đổi bất kỳ trường criteria nào, tăng generation và abort preview request đang chạy (F05)
  function handleCriteriaChange(setter, value) {
    if (saveAbortRef.current) return;
    setter(value);
    generationRef.current += 1;
    if (previewAbortRef.current) {
      previewAbortRef.current.abort();
      previewAbortRef.current = null;
    }
    setPreviewResult(null);
    setSaveSuccessId("");
    setError("");
    setBusy(false);
  }

  const [prevUserKey, setPrevUserKey] = useState(() => `${user?.id || ""}:${user?.role || ""}`);
  const currentUserKey = `${user?.id || ""}:${user?.role || ""}`;

  // Bảo vệ preview/save khi switch account / logout (F05) - state adjustment an toàn trong render (không đụng ref)
  if (currentUserKey !== prevUserKey) {
    setPrevUserKey(currentUserKey);
    setPreviewResult(null);
    setSaveSuccessId("");
    setError("");
    setBusy(false);
    setSaving(false);
  }

  // Hủy các request đang chạy khi user thay đổi (F05) - thực hiện trong effect an toàn cho refs
  useEffect(() => {
    generationRef.current += 1;
    if (previewAbortRef.current) {
      previewAbortRef.current.abort();
      previewAbortRef.current = null;
    }
    if (saveAbortRef.current) {
      saveAbortRef.current.abort();
      saveAbortRef.current = null;
    }
  }, [user?.id, user?.role]);

  // Bảo vệ cleanup khi unmount (F05)
  useEffect(() => {
    return () => {
      generationRef.current += 1;
      if (previewAbortRef.current) {
        previewAbortRef.current.abort();
        previewAbortRef.current = null;
      }
      if (saveAbortRef.current) {
        saveAbortRef.current.abort();
        saveAbortRef.current = null;
      }
    };
  }, []);

  /** C-ITIN-AREA: called with every change of start branch, before the effect below loads that branch's places. */
  function resetLocations() {
    setLoadingLocations(true);
    setLocations([]);
    setStartLocationId("");
    setPlaceChoice({});
    setLocationsEmpty(null);
    setLocationError("");
  }

  // C-ITIN-AREA: with a start branch only the places in its 30 km area are offered, nearest first; a newer branch
  // choice aborts the older load and its late answer is ignored.
  useEffect(() => {
    let active = true;
    const ctrl = new globalThis.AbortController();
    (startBranchId ? listAreaLocations(startBranchId, ctrl.signal) : listActiveLocations(ctrl.signal))
      .then((data) => {
        if (!active) return;
        const area = locationArea(data);
        setNamesById(area.names);
        setLocations(area.selectable);
        setLocationsEmpty(area.empty);
        const linkedStart = linkedStartRef.current && area.selectable.find((l) => l.id === linkedStartRef.current);
        linkedStartRef.current = "";
        setStartLocationId(linkedStart ? linkedStart.id : area.selectable[0]?.id || "");
        const cats = Array.from(
          new Map(area.selectable.map((l) => [l.categoryId, { id: l.categoryId, name: l.categoryName }])).values()
        );
        setCategories(cats);
        // A preferred category the new area does not have is dropped, so the form shows what is sent.
        setPreferredCategoryId((current) => (cats.some((cat) => cat.id === current) ? current : ""));
        setLoadingLocations(false);
      })
      .catch((err) => {
        if (!active) return;
        setLocationError(err?.response?.data?.message || err.message || "Không thể tải danh mục địa điểm.");
        setLoadingLocations(false);
      });
    return () => {
      active = false;
      ctrl.abort();
    };
  }, [startBranchId]);

  useEffect(() => {
    let active = true;
    listBranches()
      .then((data) => {
        if (!active) return;
        const activeBranches = (data || []).filter((b) => b.status === "ACTIVE");
        setBranches(activeBranches);
        setBranchLoadError(false);
        // A linked branch that is not ACTIVE is dropped, only while it is still the one chosen.
        const linkedBranch = planLink?.startBranchId;
        if (linkedBranch && chosenBranchRef.current === linkedBranch && !activeBranches.some((b) => b.id === linkedBranch)) {
          chosenBranchRef.current = "";
          resetLocations();
          setStartBranchId("");
          setReturnToBranch(false);
        }
      })
      .catch(() => {
        if (!active) return;
        setBranches([]);
        setBranchLoadError(true);
      });
    return () => { active = false; };
  }, [branchLoadAttempt, planLink]);

  async function handlePreview(e) {
    e.preventDefault();
    await runPreview({});
  }

  /** RT-ITIN-NOPLAN: a checked suggestion fills the form and asks the backend again; it is never applied silently. */
  async function applySuggestion(criteria) {
    if (busy || saveAbortRef.current) return;
    setCustomTime(true);
    setStartTime(criteria.startTime);
    setEndTime(criteria.endTime);
    setStartLocationId(criteria.startLocationId);
    await runPreview(criteria);
  }

  async function runPreview(overrides) {
    if (pendingEmailVerification) {
      setError("Bạn cần xác thực email trước khi dùng AI lập hành trình.");
      return;
    }
    if (saveAbortRef.current) return;
    setError("");
    setPreviewResult(null);
    setSaveSuccessId("");
    setBusy(true);

    const gen = ++generationRef.current;
    if (previewAbortRef.current) {
      previewAbortRef.current.abort();
    }
    const ctrl = new globalThis.AbortController();
    previewAbortRef.current = ctrl;

    try {
      const payload = {
        tripDate,
        startTime,
        endTime,
        startLocationId: startField(startLocationId),
        preferredCategoryId: preferredCategoryId || null,
        ...branchFields(startBranchId, returnToBranch),
        lunchBreak,
        ...constraintFields(placeChoice, overrides.startLocationId || startLocationId, locations),
        ...overrides,
      };
      const res = await previewItinerary(payload, ctrl.signal);
      if (gen !== generationRef.current) return;

      setPreviewResult(res);
      setSaveTitle(`Hành trình Đà Nẵng · Ngày ${formatDateVn(tripDate)}`);
    } catch (err) {
      if (gen !== generationRef.current) return;
      setError(err?.response?.data?.message || err.message || "Lập lịch trình thất bại.");
    } finally {
      if (gen === generationRef.current) {
        setBusy(false);
      }
    }
  }

  async function handleSave(e) {
    e.preventDefault();
    if (pendingEmailVerification) {
      setError("Bạn cần xác thực email trước khi lưu hành trình.");
      return;
    }
    if (saveAbortRef.current) return;
    if (!user || user.role !== "USER") {
      navigate("/login");
      return;
    }
    if (!previewResult || !previewResult.fingerprint || previewResult.status !== "VALIDATED" || previewOnlyMessage(previewResult)) {
      return;
    }

    setSaving(true);
    setError("");

    if (saveAbortRef.current) {
      saveAbortRef.current.abort();
    }
    const ctrl = new globalThis.AbortController();
    saveAbortRef.current = ctrl;
    const saveGen = ++generationRef.current;

    try {
      // Gửi đúng tiêu chí đã được preview và fingerprint đã xác thực (F02, F05)
      const payload = {
        title: saveTitle.trim() || `Hành trình Đà Nẵng · Ngày ${formatDateVn(previewResult.criteria.tripDate)}`,
        fingerprint: previewResult.fingerprint,
        tripDate: previewResult.criteria.tripDate,
        startTime: previewResult.criteria.startTime,
        endTime: previewResult.criteria.endTime,
        startLocationId: previewResult.criteria.startLocationId,
        preferredCategoryId: previewResult.criteria.preferredCategoryId || null,
        orderedLocationIds: previewResult.orderedLocationIds,
        mustVisitIds: previewResult.criteria.mustVisitIds || [],
        excludedIds: previewResult.criteria.excludedIds || [],
      };
      const saved = await saveItinerary(payload, ctrl.signal);
      if (saveGen !== generationRef.current) return;
      setSaveSuccessId(saved.id);
    } catch (err) {
      if (saveGen !== generationRef.current) return;
      if (err?.name === "AbortError" || err?.code === "ERR_CANCELED") {
        return;
      }
      if (err.code === "ECONNABORTED" || err.message?.includes("timeout") || !err.response) {
        setError(
          "Yêu cầu lưu hành trình bị gián đoạn do mạng hoặc hết thời gian chờ. Trạng thái lưu có thể chưa rõ, vui lòng kiểm tra danh sách 'Hành trình đã lưu' trước khi thử lại."
        );
      } else if (err.response?.status === 409) {
        setError(
          "Dữ liệu lộ trình hoặc giờ hoạt động của địa điểm đã thay đổi so với thời điểm xem trước. Vui lòng bấm 'Lập lịch' để cập nhật lại trước khi lưu."
        );
      } else {
        setError(err?.response?.data?.message || err.message || "Lưu hành trình thất bại.");
      }
    } finally {
      if (saveAbortRef.current === ctrl) saveAbortRef.current = null;
      if (saveGen === generationRef.current) {
        setSaving(false);
      }
    }
  }

  const isCustomer = user && user.role === "USER";

  const planContent = (
    <>
      <details className="rounded-xl border border-slate-200 p-4 text-sm text-slate-600">
        <summary className="cursor-pointer font-semibold">Cách tính</summary>
        <p className="font-semibold">Nguyên tắc tính toán:</p>
        <ul className="mt-1 list-disc pl-5 space-y-1">
          <li>Chỉ kết hợp 2–4 điểm tham quan có dữ liệu giờ mở cửa và thời lượng được kiểm chứng.</li>
          <li>Thời gian di chuyển từng chặng là ước tính lái xe của OSRM trên bản đồ đường bộ OpenStreetMap (làm tròn lên phút), chưa tính tắc đường hay giao thông lúc đi.</li>
          <li>Không bịa đặt giờ mở cửa, giá vé, hay tuyến đường giả định.</li>
          <li className="font-medium text-amber-900">
            Lưu ý: Lộ trình và thời gian được tính từ điểm xuất phát tới lần lượt các điểm tham quan. Nếu chọn trạm nhận xe, tổng hành trình gồm chặng từ trạm đến điểm tham quan đầu tiên (và chặng quay về trạm nếu chọn); hành trình này chỉ xem trước, chưa lưu được.
          </li>
        </ul>
      </details>

      <div className="mt-6 grid items-start gap-8 lg:grid-cols-[380px_minmax(0,1fr)]">
        {pendingEmailVerification ? <div className="lg:col-span-2 rounded-lg border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">Bạn cần <Link className="font-semibold underline" to="/verify-email">xác thực email</Link> trước khi dùng AI lập hoặc lưu hành trình.</div> : null}
        <form className="h-fit min-w-0 space-y-5 rounded-3xl border border-slate-200 bg-white p-6 shadow-sm lg:sticky lg:top-6" onSubmit={handlePreview}>
          <header>
            <p className="text-xs font-bold tracking-widest text-slate-500">KẾ HOẠCH THAM QUAN</p>
            <h2 className="mt-2 text-2xl font-bold tracking-tight">Lịch tham quan trong ngày</h2>
            <p className="mt-3 text-sm leading-6 text-slate-600">Chọn ngày, khung giờ và trạm nhận xe — hệ thống tự xếp lịch tham quan.</p>
            <p className="mt-2 text-xs text-slate-500">Đà Nẵng – Hội An (Vùng kiểm chứng OSRM)</p>
          </header>
          <fieldset disabled={saving} className="space-y-4 [&_.field]:rounded-xl [&_.field]:border [&_.field]:border-slate-200 [&_.field]:p-3 [&_.field>span]:text-xs [&_.field>span]:font-bold">
          <Field label="Trạm nhận xe – xuất phát (không bắt buộc)" hint="Nếu chọn, hệ thống tính thêm chặng từ trạm đến điểm tham quan đầu tiên.">
            <select
              value={startBranchId}
              data-testid="start-branch"
              onChange={(e) => {
                if (e.target.value !== startBranchId) resetLocations();
                chosenBranchRef.current = e.target.value;
                handleCriteriaChange(setStartBranchId, e.target.value);
                if (!e.target.value) setReturnToBranch(false);
              }}
            >
              <option value="">Không tính chặng từ trạm</option>
              {branches.map((b) => (
                <option key={b.id} value={b.id}>{b.name}</option>
              ))}
            </select>
          </Field>
          {startBranchId && (
            <p className="text-xs text-slate-500" data-testid="branch-area-note">
              Chỉ gợi ý điểm cách chi nhánh tối đa 30 km (đường chim bay). Muốn ghé điểm trên đường đến chi nhánh khác?{" "}
              <Link className="font-semibold underline" data-testid="route-tab-link"
                to={`/ai/itinerary?${new URLSearchParams({ tab: "route", pickupBranchId: startBranchId })}`}>
                Mở “Lộ trình chuyến đi”
              </Link>
            </p>
          )}
          {branchLoadError && (
            <div className="text-sm text-red-700">
              <p role="alert">Không tải được danh sách trạm.</p>
              <button type="button" data-testid="branch-load-retry" className="font-semibold underline"
                onClick={() => setBranchLoadAttempt((attempt) => attempt + 1)}>
                Thử lại
              </button>
            </div>
          )}
          {startBranchId && (
            <label className="flex items-center gap-2 text-sm text-slate-700">
              <input
                type="checkbox"
                checked={returnToBranch}
                onChange={(e) => handleCriteriaChange(setReturnToBranch, e.target.checked)}
              />
              Quay về trạm này sau điểm tham quan cuối
            </label>
          )}

          <Field label="Ngày xuất phát" hint={`Định dạng hiển thị: ${formatDateVn(tripDate)}`}>
            <input
              type="date"
              required
              min={todayStr}
              max={maxDateStr}
              value={tripDate}
              onChange={(e) => handleCriteriaChange(setTripDate, e.target.value)}
            />
          </Field>

          <section className="rounded-xl border border-slate-200 p-3" aria-label="Khung giờ">
            <p className="mb-3 text-xs font-bold">Khung giờ</p>
            <div className="flex flex-wrap gap-2">
              {[...TIME_PRESETS, { label: "Tùy chỉnh" }].map((slot) => {
                const selected = slot.start ? !customTime && startTime === slot.start && endTime === slot.end : customTime;
                return <button key={slot.label} type="button" aria-pressed={selected}
                  className={`rounded-lg border px-3 py-2 text-sm ${selected ? "border-slate-900 bg-slate-900 text-white" : "border-slate-200 text-slate-600 hover:bg-slate-50"}`}
                  onClick={() => handleCriteriaChange(() => {
                    setCustomTime(!slot.start);
                    if (slot.start) { setStartTime(slot.start); setEndTime(slot.end); }
                  })}>{slot.label}</button>;
              })}
            </div>
            {customTime && (
          <div className="grid grid-cols-2 gap-3">
            <Field label="Giờ bắt đầu">
              <input
                type="time"
                required
                value={startTime}
                onChange={(e) => handleCriteriaChange(setStartTime, e.target.value)}
              />
            </Field>
            <Field label="Giờ kết thúc">
              <input
                type="time"
                required
                value={endTime}
                onChange={(e) => handleCriteriaChange(setEndTime, e.target.value)}
              />
            </Field>
          </div>

            )}
          </section>

          <details className="space-y-3">
            <summary className="cursor-pointer text-sm font-semibold">Tùy chọn thêm</summary>
          <Field label="Điểm tham quan đầu tiên" hint="Hành trình đi lần lượt từ điểm này qua các điểm tham quan khác.">
            {loadingLocations ? (
              <select disabled value="">
                <option value="">Đang tải danh mục địa điểm...</option>
              </select>
            ) : locationError ? (
              <p role="alert" className="text-sm text-rose-600" data-testid="location-load-error">{locationError}</p>
            ) : locations.length === 0 ? (
              <p className="text-sm text-amber-700" data-testid="location-empty">
                {emptyAreaMessage(locationsEmpty, startBranchId ? branches.find((b) => b.id === startBranchId)?.name || "chi nhánh đã chọn" : null)}
              </p>
            ) : (
              <select
                required
                value={startLocationId}
                onChange={(e) => handleCriteriaChange((next) => {
                  setStartLocationId(next);
                  setPlaceChoice((choices) => withoutChoice(choices, next));
                }, e.target.value)}
              >
                <option value={AUTO_START}>{AUTO_START_LABEL}</option>
                {locations.map((loc) => (
                  <option key={loc.id} value={loc.id}>
                    {loc.name} ({loc.categoryName} · {loc.metadata.durationMinutes}p)
                  </option>
                ))}
              </select>
            )}
          </Field>

          <Field label="Sở thích ưu tiên (không bắt buộc)">
            <select
              value={preferredCategoryId}
              onChange={(e) => handleCriteriaChange(setPreferredCategoryId, e.target.value)}
            >
              <option value="">Tất cả danh mục</option>
              {categories.map((cat) => (
                <option key={cat.id} value={cat.id}>
                  {cat.name}
                </option>
              ))}
            </select>
          </Field>

          {locations.length > 1 && (
            <fieldset className="space-y-2" data-testid="place-constraints">
              <legend className="text-sm font-semibold text-slate-700">Điểm phải ghé / bỏ qua (không bắt buộc)</legend>
              <p className="text-xs text-slate-500">Chọn tối đa {MAX_MUST_VISIT} điểm phải ghé. Điểm bỏ qua không được xếp vào lịch.</p>
              {locations.filter((loc) => loc.id !== startLocationId).map((loc) => (
                <label key={loc.id} className="flex items-center justify-between gap-2 text-sm text-slate-700">
                  <span className="min-w-0 truncate">{loc.name}</span>
                  <select
                    aria-label={`Lựa chọn cho ${loc.name}`}
                    className="w-36 shrink-0"
                    value={placeChoice[loc.id] || ""}
                    onChange={(e) => handleCriteriaChange(setPlaceChoice, { ...placeChoice, [loc.id]: e.target.value })}
                  >
                    <option value="">Tùy hệ thống</option>
                    <option value={MUST} disabled={!canMarkMust(placeChoice, startLocationId, locations, loc.id)}>Phải ghé</option>
                    <option value={SKIP}>Bỏ qua</option>
                  </select>
                </label>
              ))}
            </fieldset>
          )}

          <label className="flex items-center gap-2 text-sm text-slate-700">
            <input
              type="checkbox"
              data-testid="lunch-break"
              checked={lunchBreak}
              onChange={(e) => handleCriteriaChange(setLunchBreak, e.target.checked)}
            />
            {LUNCH_OPTION_LABEL}
          </label>

          </details>

          {error && <div className="rounded bg-rose-50 p-3 text-sm text-rose-600">{error}</div>}

          <button
            type="submit"
            disabled={pendingEmailVerification || saving || busy || loadingLocations || locations.length === 0}
            className="btn min-h-12 w-full justify-center"
          >
            {busy ? "Đang tính toán tuyến đường..." : "Lập lịch"}
          </button>
          </fieldset>
        </form>

        <div className="space-y-6">
          {previewResult ? (
            <div className="space-y-6">
              {previewResult.status === "VALIDATED" ? (
                <>
                  <div className="panel space-y-4">
                    {autoStartLine(previewResult.criteria, namesById) && (
                      <p className="rounded-lg bg-sky-50 p-3 text-sm text-sky-900" data-testid="auto-start-note">{autoStartLine(previewResult.criteria, namesById)}</p>
                    )}
                    <PlanTimeline plan={previewResult} />
                    <details className="space-y-4 rounded-xl border border-slate-200 p-4">
                      <summary className="cursor-pointer text-sm font-semibold">Xem chi tiết</summary>
                      <p className="text-sm text-slate-500">Ngày {formatDateVn(previewResult.criteria.tripDate)} · {previewHeading("VALIDATED")}</p>
                      {planSourceLabel(previewResult.planSource) && <p data-testid="plan-source" className="text-sm text-slate-600">{planSourceLabel(previewResult.planSource)}</p>}
                      {candidateSetLines(previewResult.candidateSet, namesById).length > 0 && (
                        <ul className="list-disc pl-5 text-xs text-slate-500" data-testid="candidate-set">
                          {candidateSetLines(previewResult.candidateSet, namesById).map((line) => <li key={line}>{line}</li>)}
                        </ul>
                      )}
                      <BranchJourneyBlock view={branchJourneyView(previewResult.branchJourney)} />
                      <ExplanationBlock view={explanationView(previewResult.explanation, previewResult.items)} />
                      {previewResult.items.map((item) => <div key={item.locationId} className="text-sm text-slate-600">
                        <h3 className="font-semibold">{item.locationName}</h3>
                        {item.fullHoursDescription && <p>Lịch mở cửa: {item.fullHoursDescription}</p>}
                        {item.hoursEvidenceUrl && <p>Nguồn kiểm chứng: <a href={item.hoursEvidenceUrl} target="_blank" rel="noreferrer" className="break-all text-sky-600 underline">{item.hoursEvidenceUrl}</a></p>}
                        {item.osmAttribution && <p className="text-xs">{item.osmAttribution}</p>}
                      </div>)}
                    </details>

                    <div className="border-t border-slate-100 pt-4">
                      {previewOnlyMessage(previewResult) ? (
                        <p className="rounded-lg bg-amber-50 p-3 text-sm text-amber-900"
                          data-testid={previewResult.branchJourney ? "branch-preview-only" : "lunch-preview-only"}>{previewOnlyMessage(previewResult)}</p>
                      ) : saveSuccessId ? (
                        <div className="rounded-lg bg-emerald-50 p-4 text-emerald-800">
                          <p className="font-semibold">Hành trình đã được lưu thành công!</p>
                          <div className="mt-2 flex gap-3">
                            <Link to={`/user/itineraries/${saveSuccessId}`} className="btn text-sm">
                              Xem hành trình đã lưu →
                            </Link>
                            <Link to="/user/itineraries" className="btn-secondary text-sm">
                              Danh sách hành trình
                            </Link>
                          </div>
                        </div>
                      ) : (
                        <form onSubmit={handleSave} className="flex flex-wrap items-center gap-3">
                          <input
                            type="text"
                            required
                            maxLength={200}
                            value={saveTitle}
              onChange={(e) => setSaveTitle(e.target.value)}
              disabled={saving}
                            placeholder="Đặt tên cho hành trình..."
                            className="flex-1 min-w-[200px]"
                          />
                          {isCustomer ? (
                            <button
                              type="submit"
                              disabled={pendingEmailVerification || saving}
                              className="btn"
                            >
                              {saving ? "Đang lưu..." : "Lưu vào tài khoản"}
                            </button>
                          ) : (
                            <button
                              type="button"
                              onClick={() => navigate("/login")}
                              className="btn-secondary"
                            >
                              Đăng nhập tài khoản để lưu
                            </button>
                          )}
                        </form>
                      )}
                    </div>
                  </div>
                </>
              ) : (
                <div className="panel space-y-3">
                  <span className="inline-block rounded bg-amber-100 px-2.5 py-1 text-xs font-semibold text-amber-800">
                    {previewHeading(previewResult.status)}
                  </span>
                  {previewExplanation(previewResult) && (
                    <p className="text-sm text-slate-700" data-testid="preview-explanation">{previewExplanation(previewResult)}</p>
                  )}
                  {candidateSetLines(previewResult.candidateSet, namesById).length > 0 && (
                    <ul className="list-disc pl-5 text-xs text-slate-500" data-testid="candidate-set">
                      {candidateSetLines(previewResult.candidateSet, namesById).map((line) => <li key={line}>{line}</li>)}
                    </ul>
                  )}
                  <p className="text-sm text-slate-700">
                    Chi tiết từ hệ thống:
                  </p>
                  <ul className="list-disc pl-5 text-sm text-slate-600 space-y-1">
                    {previewResult.notices && previewResult.notices.length > 0 ? (
                      previewResult.notices.map((n, i) => <li key={i}>{n}</li>)
                    ) : (
                      <li>Khung giờ hoặc tuyến đường giữa các điểm không khả thi.</li>
                    )}
                  </ul>
                  {suggestionButtons(previewResult, namesById).length > 0 && (
                    <div className="space-y-2" data-testid="plan-suggestions">
                      <p className="text-sm text-slate-700">
                        Gợi ý đã kiểm tuyến (bấm để xem trước lại với thay đổi này; yêu cầu của bạn chỉ đổi khi bạn bấm):
                      </p>
                      <div className="flex flex-wrap gap-2">
                        {suggestionButtons(previewResult, namesById).map((s) => (
                          <button key={s.key} type="button" className="btn-secondary" disabled={busy}
                            onClick={() => applySuggestion(s.criteria)}>
                            {s.label}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                  {noPlanHint(previewResult) && (
                    <p className="text-xs text-slate-500" data-testid="no-plan-hint">{noPlanHint(previewResult)}</p>
                  )}
                </div>
              )}
            </div>
          ) : (
            <p className="py-8 text-sm text-slate-500">Chọn khung giờ rồi bấm “Lập lịch” để xem hành trình của bạn.</p>
          )}
        </div>
      </div>
    </>
  );

  return (
    <Page
      title="Gợi ý lộ trình cho chuyến thuê"
      description="Hệ thống tính thứ tự điểm đến phù hợp nhất và ước tính thời gian từng chặng bằng OSRM."
    >
      {user?.role === "USER" && !pendingEmailVerification ? (
        <Tabs
          label="Phần của trang lập hành trình"
          defaultValue={routeLink ? "route" : "plan"}
          tabs={[
            { id: "plan", label: "Kế hoạch tham quan", content: planContent },
            { id: "route", label: "Lộ trình chuyến đi", content: <TripRoutePanel initialPickupBranchId={routeLink?.pickupBranchId} initialReturnBranchId={routeLink?.returnBranchId} /> },
          ]}
        />
      ) : planContent}
    </Page>
  );
}

const TIME_PRESETS = [
  { label: "Cả ngày 08:00–17:00", start: "08:00", end: "17:00" },
  { label: "Buổi sáng 08:00–12:00", start: "08:00", end: "12:00" },
  { label: "Buổi chiều 13:00–17:00", start: "13:00", end: "17:00" },
];

/**
 * C-ITIN-AREA: the places a load returned. Every named place keeps its name (the backend may explain one it left
 * out); only those with a visit duration can be chosen. {@code empty} says why nothing can be chosen: NONE (no place
 * at all) or NO_DATA (places, none with a duration); null when something can be chosen.
 */
export function locationArea(data) {
  const all = Array.isArray(data) ? data : [];
  const selectable = all.filter((l) => l?.id && l.metadata && l.metadata.durationMinutes > 0);
  const empty = selectable.length ? null : all.length ? "NO_DATA" : "NONE";
  return { names: Object.fromEntries(all.filter((l) => l?.id && l.name).map((l) => [l.id, l.name])), selectable, empty };
}

/** C-ITIN-AREA: the message shown instead of the start place list when nothing can be chosen. */
export function emptyAreaMessage(empty, branchName) {
  if (!branchName) return "Chưa có địa điểm nào có dữ liệu kiểm chứng.";
  return empty === "NO_DATA"
    ? `Các điểm trong khu vực 30 km quanh ${branchName} chưa có đủ dữ liệu (thời lượng tham quan) để lập lịch.`
    : `Danh mục chưa có điểm tham quan nào trong khu vực 30 km quanh ${branchName}.`;
}

/**
 * C-ITIN-CHAT2: what a chat link to the plan tab fills in (?tab=plan&date=&start=&end=&startBranchId=&startLocationId=),
 * or null when the link is not one. A day outside today..max, a malformed or backward window and odd ids are dropped.
 */
export function planTabQuery(query, todayStr, maxDateStr) {
  if (query.get("tab") !== "plan") return null;
  const id = (v) => (typeof v === "string" && /^[A-Za-z0-9_-]{1,36}$/.test(v) ? v : "");
  const day = query.get("date");
  // A real calendar day only: 2027-02-30 is dropped, not rolled over.
  const real = (v) => { const d = new Date(`${v}T00:00:00Z`); return !Number.isNaN(d.getTime()) && d.toISOString().slice(0, 10) === v; };
  const tripDate = typeof day === "string" && /^\d{4}-\d{2}-\d{2}$/.test(day) && real(day) && day >= todayStr && day <= maxDateStr ? day : "";
  const hhmm = (v) => (typeof v === "string" && /^([01]\d|2[0-3]):[0-5]\d$/.test(v) ? v : "");
  let startTime = hhmm(query.get("start")), endTime = hhmm(query.get("end"));
  if (!startTime || !endTime || startTime >= endTime) { startTime = ""; endTime = ""; }
  return { tripDate, startTime, endTime, startBranchId: id(query.get("startBranchId")), startLocationId: id(query.get("startLocationId")) };
}

/** P7b: the branches of a chat link to the trip route tab, or null when the link is not one (both ids short and set). */
export function routeTabQuery(query) {
  if (query.get("tab") !== "route") return null;
  const id = (v) => (typeof v === "string" && /^[A-Za-z0-9_-]{1,36}$/.test(v) ? v : "");
  const pickupBranchId = id(query.get("pickupBranchId")), returnBranchId = id(query.get("returnBranchId"));
  return { pickupBranchId, returnBranchId };
}

/** G5: who wrote the wording of a VALIDATED plan; the schedule itself always comes from the backend. */
function ExplanationBlock({ view }) {
  if (!view) return null;
  return (
    <section
      className={`rounded-lg border p-4 text-sm ${view.source === "GEMINI" ? "border-violet-200 bg-violet-50" : "border-slate-200 bg-slate-50"}`}
      data-testid="itinerary-explanation"
      data-source={view.source}
    >
      <h3 className="font-semibold text-slate-900">Giải thích</h3>
      <p className="mt-1 text-xs text-slate-500" data-testid="explanation-label">{view.label}</p>
      {view.summary && <p className="mt-2 text-slate-700">{view.summary}</p>}
      {view.notes.length > 0 && (
        <ol className="mt-2 list-decimal space-y-1 pl-5 text-slate-700">
          {view.notes.map((note) => (
            <li key={note.locationId}>
              <span className="font-medium text-slate-900">{note.name}:</span> {note.note}
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}

function BranchJourneyBlock({ view }) {
  if (!view) return null;
  return (
    <div className="rounded-lg border border-sky-200 bg-sky-50 p-3 text-sm text-sky-900" data-testid="branch-journey">
      <ul className="list-disc space-y-1 pl-5">
        {view.lines.map((line) => <li key={line}>{line}</li>)}
      </ul>
      <p className="mt-2 font-medium">
        Tổng hành trình gồm chặng chi nhánh: ~{view.totalTravelMinutes} phút lái xe · {view.totalDistanceKm} km · kết thúc {view.finishTime}
      </p>
    </div>
  );
}

function TravelLeg({ minutes, km }) {
  return <p className="py-3 text-xs text-slate-500">🚗 {minutes} phút · {Number(km).toFixed(1)} km</p>;
}

function PlanTimeline({ plan }) {
  const journey = plan.branchJourney;
  const items = plan.items;
  const finish = planFinish(plan);
  const lunch = lunchView(plan.lunchBreak);
  const lunchRow = lunch && <li className="relative pl-7" data-testid="timeline-lunch">
    <span className="absolute -left-4 bg-white px-1" aria-hidden="true">🍽</span>
    <p className="text-sm font-medium text-slate-500">{lunch.time}</p>
    <h3 className="mt-1 font-semibold text-slate-900">{lunch.text}</h3>
    {lunch.idle && <p className="text-xs text-amber-700">{lunch.idle}</p>}
  </li>;
  const minutes = journey ? journey.totalTravelMinutes : plan.totals.totalTravelMinutes;
  const km = journey ? journey.totalDistanceKm : plan.totals.totalDistanceMeters / 1000;
  return <section aria-label="Lịch tham quan">
    <h2 className="text-xl font-bold leading-relaxed" data-testid="plan-summary">
      {items.length} điểm · {planStart(plan) || "—"} → {finish || "—"} · {minutes} phút lái xe · {Number(km).toFixed(1)} km
    </h2>
    <ol className="ml-4 mt-6 border-l-2 border-slate-200">
      {journey?.outbound && <li className="relative pl-7" data-testid="timeline-start-branch">
        <span className="absolute -left-4 bg-white px-1" aria-hidden="true">⌂</span>
        <p className="text-sm text-slate-500">{plan.criteria.startTime} · Nhận xe</p>
        <h3 className="font-semibold">{journey.outbound.branchName}</h3>
        <TravelLeg minutes={journey.outbound.travelMinutes} km={journey.outbound.distanceKm} />
      </li>}
      {lunch?.afterStops === 0 && lunchRow}
      {items.map((item, index) => <Fragment key={item.locationId}><li className="relative pl-7">
        <span className="absolute -left-4 flex h-8 w-8 items-center justify-center rounded-full bg-slate-900 text-xs font-bold text-white">{index + 1}</span>
        <p className="text-sm font-medium text-slate-500">{item.arrival}–{item.departure}</p>
        <h3 className="mt-1 font-semibold text-slate-900">{item.locationName}</h3>
        {plan.criteria?.mustVisitIds?.includes(item.locationId) && <p className="text-xs font-medium text-emerald-700" data-testid="must-visit-tag">Điểm bạn chọn phải ghé</p>}
        <p className="mt-1 text-sm text-slate-500">Tham quan {item.dwellMinutes} phút</p>
        {item.waitMinutes > 0 && <p className="text-xs text-amber-700">Chờ mở cửa: {item.waitMinutes} phút</p>}
        {index < items.length - 1 && item.travelToNextMinutes != null && lunch?.afterStops !== index + 1
          && <TravelLeg minutes={item.travelToNextMinutes} km={item.distanceToNextMeters / 1000} />}
      </li>
      {lunch?.afterStops === index + 1 && lunchRow}
      {lunch?.afterStops === index + 1 && index < items.length - 1 && item.travelToNextMinutes != null
        && <li className="relative pl-7"><TravelLeg minutes={item.travelToNextMinutes} km={item.distanceToNextMeters / 1000} /></li>}
      </Fragment>)}
      {journey?.inbound && <li className="relative pl-7" data-testid="timeline-return-branch">
        <TravelLeg minutes={journey.inbound.travelMinutes} km={journey.inbound.distanceKm} />
        <span className="absolute -left-4 bg-white px-1" aria-hidden="true">⌂</span>
        <p className="text-sm text-slate-500">{journey.finishTime} · Về trạm</p>
        <h3 className="font-semibold">{journey.inbound.branchName}</h3>
      </li>}
    </ol>
  </section>;
}
