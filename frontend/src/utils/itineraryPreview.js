// Presentation of itinerary preview outcomes: who chose the order, which candidates were used and why
// others were left out. Pure functions; the backend remains the authority for every value shown.

const STATUS_HEADINGS = {
  VALIDATED: 'HÀNH TRÌNH KHẢ THI',
  NO_FEASIBLE_PLAN: 'KHÔNG CÓ THỨ TỰ KHẢ THI',
  NEEDS_DATA: 'THIẾU DỮ LIỆU KIỂM CHỨNG',
  UNAVAILABLE: 'DỊCH VỤ TẠM THỜI GIÁN ĐOẠN',
};

const STATUS_EXPLANATIONS = {
  NO_FEASIBLE_PLAN: 'Đã xét mọi thứ tự 2–4 điểm trong tập ứng viên; không thứ tự nào vừa giờ mở cửa, thời lượng và tuyến đường trong khung giờ đã chọn.',
  NEEDS_DATA: 'Chưa đủ địa điểm có giờ mở cửa và thời lượng được kiểm chứng để lập hành trình. Đây không phải kết luận rằng không có lịch trình.',
  UNAVAILABLE: 'Dịch vụ định tuyến chưa phản hồi kịp, nên hệ thống chưa thể kết luận. Bạn có thể thử lại sau.',
};

const EXCLUSION_LABELS = {
  MISSING_METADATA: 'chưa có thông tin tham quan được kiểm chứng',
  MISSING_DURATION: 'thiếu thời lượng tham quan',
  NOT_OPEN_ON_DATE: 'không mở cửa hoặc chưa rõ giờ mở cửa ngày này',
};

export function previewHeading(status) {
  return STATUS_HEADINGS[status] || 'KHÔNG XÁC ĐỊNH ĐƯỢC KẾT QUẢ';
}

const EARLY_STOP_EXPLANATION =
  'Hệ thống dừng trước khi xét các thứ tự trong tập ứng viên, nên đây không phải kết luận đã thử mọi thứ tự. Xem lý do bên dưới.';

/**
 * Explanation for a preview result. "Every order was examined" is claimed only when the backend says so:
 * NO_FEASIBLE_PLAN from BACKEND_SEARCH with a candidate set. An early stop (e.g. the start location is
 * closed that day) carries no plan context and is explained by its notices instead.
 */
/** DEMO-H1: the backend starts this notice when the chosen branch has no drive to the start location. */
const BRANCH_OUT_OF_REGION_PREFIX = 'Không có đường lái xe từ trạm ';
const BRANCH_OUT_OF_REGION_EXPLANATION =
  'Trạm xuất phát không có đường lái xe tới điểm bắt đầu, nên chưa lập được kế hoạch. Xem lý do bên dưới.';

export function branchOutOfRegion(result) {
  return result?.status === 'NO_FEASIBLE_PLAN'
    && Array.isArray(result.notices)
    && result.notices.some((notice) => typeof notice === 'string' && notice.startsWith(BRANCH_OUT_OF_REGION_PREFIX));
}

export function previewExplanation(result) {
  const status = result?.status;
  if (branchOutOfRegion(result)) return BRANCH_OUT_OF_REGION_EXPLANATION;
  if (status === 'NO_FEASIBLE_PLAN') {
    const searched = result.planSource === 'BACKEND_SEARCH' && Boolean(result.candidateSet);
    return searched ? STATUS_EXPLANATIONS.NO_FEASIBLE_PLAN : EARLY_STOP_EXPLANATION;
  }
  return STATUS_EXPLANATIONS[status] || null;
}

const TIME_PATTERN = /^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/;

/**
 * RT-ITIN-NOPLAN: buttons for the alternatives the backend checked with the same search after a NO_FEASIBLE_PLAN.
 * A click only fills the form and asks the backend again; nothing is applied here. Malformed or unknown entries are
 * dropped. Returns [] for every other status.
 */
export function suggestionButtons(result, namesById) {
  if (result?.status !== 'NO_FEASIBLE_PLAN' || !Array.isArray(result.suggestions)) return [];
  const out = [];
  for (const s of result.suggestions) {
    if (!s || !TIME_PATTERN.test(s.startTime) || !TIME_PATTERN.test(s.endTime)) continue;
    if (typeof s.startLocationId !== 'string' || !s.startLocationId) continue;
    const count = Number.isInteger(s.locationCount) && s.locationCount >= 2 ? ` (hành trình ${s.locationCount} điểm)` : '';
    let label;
    if (s.kind === 'LATER_END') label = `Kết thúc lúc ${s.endTime}${count}`;
    else if (s.kind === 'EARLIER_START') label = `Bắt đầu lúc ${s.startTime}${count}`;
    else if (s.kind === 'OTHER_START') label = `Xuất phát từ ${plainText(s.startLocationName) || nameOf(s.startLocationId, namesById)}${count}`;
    else continue;
    out.push({
      key: `${s.kind}:${s.startLocationId}:${s.startTime}-${s.endTime}`,
      label,
      criteria: { startTime: s.startTime, endTime: s.endTime, startLocationId: s.startLocationId },
    });
  }
  return out;
}

/** Hint under a result without a plan; null when checked suggestions are shown instead. */
export function noPlanHint(result) {
  if (suggestionButtons(result).length > 0) return null;
  if (branchOutOfRegion(result)) {
    return 'Gợi ý: Chọn trạm gần các điểm tham quan hoặc bỏ chọn trạm xuất phát rồi xem lại kế hoạch.';
  }
  const searched = result?.status === 'NO_FEASIBLE_PLAN' && result.planSource === 'BACKEND_SEARCH' && Boolean(result.candidateSet);
  if (searched) {
    return 'Hệ thống chưa tìm được khung giờ hoặc điểm xuất phát khác đã kiểm tuyến cho kết quả khả thi. Bạn có thể thử ngày khác.';
  }
  return 'Gợi ý: Hãy nới rộng khung giờ (ví dụ 08:00 đến 17:30) hoặc chọn điểm xuất phát khác.';
}

export function planSourceLabel(planSource) {
  // G3: the backend computes every order itself; no language model proposes it.
  if (planSource === 'BACKEND_SEARCH') {
    return 'Thứ tự do hệ thống tính: đã xét mọi thứ tự 2–4 điểm trong tập ứng viên và chọn thứ tự vừa khung giờ, ưu tiên nhiều điểm và ít thời gian di chuyển.';
  }
  return null;
}

function nameOf(id, namesById) {
  return (namesById && namesById[id]) || id;
}

/** Lines describing the finite candidate set, or [] when the backend sent none. */
export function candidateSetLines(candidateSet, namesById) {
  if (!candidateSet) return [];
  const lines = [`Đã xét ${candidateSet.candidateIds.length} địa điểm ứng viên đủ dữ liệu.`];
  const truncated = candidateSet.truncatedLocationIds || [];
  if (truncated.length > 0) {
    lines.push(`Giới hạn tối đa ${candidateSet.candidateIds.length} điểm: chưa xét ${truncated.length} điểm khác (${truncated.map((id) => nameOf(id, namesById)).join(', ')}).`);
  }
  for (const item of candidateSet.excluded || []) {
    lines.push(`Không dùng ${nameOf(item.locationId, namesById)}: ${EXCLUSION_LABELS[item.reason] || 'thiếu dữ liệu kiểm chứng'}.`);
  }
  return lines;
}

const SYSTEM_PLAN = 'Lịch trình do hệ thống tính (OSRM)';

const TEMPLATE_REASONS = {
  DAILY_LIMIT: 'Gemini đã dùng hết lượt hôm nay',
  MINUTE_LIMIT: 'Gemini đang nhận quá nhiều yêu cầu',
  QUOTA: 'Gemini đã hết hạn mức',
  CAPACITY: 'Gemini đang bận',
  DEADLINE: 'Gemini chưa phản hồi kịp',
  TIMEOUT: 'Gemini chưa phản hồi kịp',
  PROVIDER_ERROR: 'Gemini chưa phản hồi được',
  OUTPUT_REJECTED: 'lời giải thích của Gemini không khớp số liệu lịch trình',
  NOT_CONFIGURED: 'Gemini chưa được bật',
  DISABLED: 'Gemini chưa được bật',
};

function plainText(value) {
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

/**
 * G5: the "Giải thích" block of a VALIDATED preview. The schedule stays the backend's; this only says who wrote the
 * wording. Notes are shown only when they follow the schedule exactly, one per stop in order; an unknown source shows
 * nothing. Text is returned as plain strings for React to escape.
 */
export function explanationView(explanation, items) {
  if (!explanation || typeof explanation !== 'object') return null;
  let label;
  if (explanation.source === 'GEMINI') {
    label = `${SYSTEM_PLAN}; lời giải thích do Gemini viết và đã được kiểm tra khớp số liệu.`;
  } else if (explanation.source === 'TEMPLATE') {
    const reason = TEMPLATE_REASONS[explanation.fallbackReason];
    label = `${SYSTEM_PLAN}; đây là giải thích mẫu của hệ thống${reason ? ` vì ${reason}` : ''}.`;
  } else {
    return null;
  }
  const summary = plainText(explanation.summary);
  const stops = Array.isArray(explanation.stops) ? explanation.stops : [];
  const schedule = Array.isArray(items) ? items : [];
  const aligned = stops.length === schedule.length && stops.length > 0
    && stops.every((stop, i) => stop && stop.locationId === schedule[i].locationId && plainText(stop.note));
  const notes = aligned
    ? stops.map((stop, i) => ({ locationId: stop.locationId, name: schedule[i].locationName, note: plainText(stop.note) }))
    : [];
  if (!summary && notes.length === 0) return null;
  return { source: explanation.source, label, summary, notes };
}

/**
 * P2-BRANCH (04/12/2026, owner: preview only): the legs from and back to the chosen branch, and the journey totals that
 * include them. Null when the preview has no branch.
 */
export function branchJourneyView(journey) {
  if (!journey || !journey.outbound) return null;
  const leg = (l, label) => `${label}: ${l.branchName} · ~${l.travelMinutes} phút · ${Number(l.distanceKm).toFixed(1)} km`;
  const lines = [leg(journey.outbound, 'Từ chi nhánh đến điểm đầu')];
  if (journey.inbound) lines.push(leg(journey.inbound, 'Từ điểm cuối về chi nhánh'));
  return {
    lines,
    totalTravelMinutes: journey.totalTravelMinutes,
    totalDistanceKm: Number(journey.totalDistanceKm).toFixed(1),
    finishTime: journey.finishTime,
  };
}

export const BRANCH_PREVIEW_ONLY = 'Hành trình xuất phát từ chi nhánh hiện chỉ xem trước, chưa lưu được. Bỏ chọn chi nhánh để lưu hành trình.';

/** ITIN-Q-2 (Q4, 17/12/2026): optional 60-minute lunch break starting between 11:00 and 13:30; preview only. */
export const LUNCH_OPTION_LABEL = 'Có nghỉ trưa 60 phút (bắt đầu trong 11:00–13:30)';
export const LUNCH_PREVIEW_ONLY = 'Hành trình có nghỉ trưa hiện chỉ xem trước, chưa lưu được. Bỏ chọn nghỉ trưa để lưu hành trình.';

/** The timeline row of a lunch break, or null. afterStops: stops visited before it (0 = before the first). */
export function lunchView(lunch) {
  if (!lunch) return null;
  return {
    afterStops: lunch.afterStops,
    time: `${lunch.start}–${lunch.end}`,
    text: `Nghỉ trưa ${lunch.minutes} phút`,
    idle: lunch.idleMinutes > 0 ? `Chờ đến giờ nghỉ trưa: ${lunch.idleMinutes} phút` : null,
  };
}

/** Why a VALIDATED plan cannot be saved (branch first), or null when it can. */
export function previewOnlyMessage(plan) {
  if (!plan) return null;
  if (plan.branchJourney) return BRANCH_PREVIEW_ONLY;
  if (plan.lunchBreak) return LUNCH_PREVIEW_ONLY;
  return null;
}

/** When the visits begin: a break before the first stop starts the day. */
export function planStart(plan) {
  const lunch = plan.lunchBreak;
  if (lunch && lunch.afterStops === 0) return lunch.start;
  return plan.items[0]?.arrival;
}

/** When the day ends: back at the branch, else after a break taken after the last stop, else the last departure. */
export function planFinish(plan) {
  if (plan.branchJourney?.finishTime) return plan.branchJourney.finishTime;
  const lunch = plan.lunchBreak;
  if (lunch && lunch.afterStops === plan.items.length) return lunch.end;
  return plan.items.at(-1)?.departure;
}

/** The branch fields of a preview request: none without a branch; returning needs a branch. */
export function branchFields(startBranchId, returnToBranch) {
  return startBranchId ? { startBranchId, returnToBranch: Boolean(returnToBranch) } : { startBranchId: null, returnToBranch: false };
}

/** ITIN-Q-3A (17/12/2026): at most two places the plan must hold; left-out places are never planned. */
export const MAX_MUST_VISIT = 2;
export const MUST = 'must';
export const SKIP = 'skip';

/**
 * The constraint fields of a preview request from the per-place choices: sorted IDs, never the start and only
 * places still offered (a place of another branch area or a former start is dropped).
 */
export function constraintFields(choices, startLocationId, locations) {
  const offered = new Set((locations || []).map((l) => l.id));
  const pick = (kind) => Object.entries(choices || {})
    .filter(([id, choice]) => choice === kind && id !== startLocationId && offered.has(id))
    .map(([id]) => id).sort();
  return { mustVisitIds: pick(MUST), excludedIds: pick(SKIP) };
}

/**
 * Review 17/12/2026: the choices once a place becomes the start. Its must-visit or left-out choice is dropped, so it
 * cannot come back as a third must-visit place when the start changes again (the backend refuses more than two).
 */
export function withoutChoice(choices, startLocationId) {
  if (!choices || !Object.hasOwn(choices, startLocationId)) return choices;
  const rest = { ...choices };
  delete rest[startLocationId];
  return rest;
}

/** Whether "Phải ghé" can still be chosen for this place: it already is, or fewer than two are. */
export function canMarkMust(choices, startLocationId, locations, id) {
  if (choices?.[id] === MUST) return true;
  return constraintFields(choices, startLocationId, locations).mustVisitIds.length < MAX_MUST_VISIT;
}

/** ITIN-Q-3B: the start select value that lets the backend pick the start (sent as null). */
export const AUTO_START = 'auto';
export const AUTO_START_LABEL = 'Để hệ thống chọn (thử 3 điểm, giữ lịch tốt nhất)';

/** The startLocationId to send: null when the customer lets the backend choose. */
export function startField(startLocationId) {
  return startLocationId === AUTO_START || !startLocationId ? null : startLocationId;
}

/** ITIN-Q-3B: one line naming the start the backend chose and the starts it tried; empty for a given start. */
export function autoStartLine(criteria, namesById) {
  const tried = criteria?.autoStartTriedIds;
  if (!Array.isArray(tried) || tried.length === 0 || !criteria.startLocationId) return '';
  const chosen = criteria.startLocationName || nameOf(criteria.startLocationId, namesById);
  return `Điểm đầu do hệ thống chọn: ${chosen} (đã thử ${tried.length} điểm: ${tried.map((id) => nameOf(id, namesById)).join(', ')}; giữ lịch tốt nhất).`;
}
