import { useEffect, useRef, useState } from 'react';
import { useApiData } from '../../hooks/useApiData';
import { Field } from '../common/PageKit';
import { MAX_TRIP_STOPS, suggestTripRoute } from '../../api/tripRoutes';
import { getErrorMessage } from '../../utils/roles';
import { MOBILE_LINK_WAYPOINTS, googleEmbedKey, googleEmbedUrl } from '../../utils/googleEmbed';

const km = (meters) => (meters / 1000).toLocaleString('vi-VN', { maximumFractionDigits: 1 });
const minutes = (seconds) => Math.max(1, Math.ceil(seconds / 60));

export function hoursText(hours) {
  if (!hours || hours.state === 'UNKNOWN') return 'Giờ mở cửa: chưa xác minh';
  if (hours.state === 'CLOSED') return 'Đóng cửa ngày này';
  if (hours.state === 'OPEN_24H') return 'Mở cả ngày';
  return `Mở ${hours.intervals.map((i) => `${i.start}–${i.end}${i.nextDay ? ' (hôm sau)' : ''}`).join(', ')}`;
}

const DAYS = [['MONDAY', 'Thứ 2'], ['TUESDAY', 'Thứ 3'], ['WEDNESDAY', 'Thứ 4'], ['THURSDAY', 'Thứ 5'], ['FRIDAY', 'Thứ 6'], ['SATURDAY', 'Thứ 7'], ['SUNDAY', 'Chủ nhật']];
const WEEKEND = new Set(['SATURDAY', 'SUNDAY']);
const dayOf = (isoDate) => DAYS[(new Date(`${isoDate}T00:00:00Z`).getUTCDay() + 6) % 7][0];
export const dateVn = (isoDate) => isoDate ? isoDate.split('-').reverse().join('/') : '';

/** "07:30", or "00:30 ngày 20/12/2026" when the moment falls on another day than the trip date. */
export const momentText = (moment, tripDate) => `${moment.time}${moment.date !== tripDate ? ` ngày ${dateVn(moment.date)}` : ''}`;
export const visitText = (minutes) => minutes != null ? `tham quan ước tính ${minutes} phút` : 'thời lượng tham quan chưa xác minh';

/** "đến khoảng 07:30 — đang mở cửa"; the date is added when the arrival falls on another day than the trip date. */
export function arrivalText(arrival, tripDate) {
  if (!arrival) return '';
  const when = momentText(arrival, tripDate);
  const state = { OPEN: 'đang mở cửa', OPENS_LATER: `chưa mở, mở lúc ${arrival.opensAt}`, CLOSED: 'đã đóng cửa lúc đó', UNKNOWN: 'chưa xác minh giờ mở cửa' }[arrival.availability];
  return `đến khoảng ${when} — ${state}`;
}

/** Opening hours Monday → Sunday, weekend highlighted; a special date (exception) on the trip day is pointed out. */
export function WeeklyHours({ candidate, tripDate }) {
  if (!candidate.weeklyHours) return null;
  const tripDay = dayOf(tripDate);
  const special = candidate.hoursOnDate && JSON.stringify(candidate.hoursOnDate) !== JSON.stringify(candidate.weeklyHours[tripDay]);
  const evidence = candidate.hoursEvidence;
  return <details className="mt-1 text-xs">
    <summary>Giờ mở cửa cả tuần</summary>
    <ul className="mt-1 space-y-0.5">
      {DAYS.map(([key, label]) => <li key={key} className={WEEKEND.has(key) ? 'font-semibold' : undefined}>
        {label}{WEEKEND.has(key) ? ' (cuối tuần)' : ''}: {hoursText(candidate.weeklyHours[key]).replace('Giờ mở cửa: ', '').replace('Đóng cửa ngày này', 'Đóng cửa')}
      </li>)}
    </ul>
    {special && <p>Ngày {dateVn(tripDate)} có lịch riêng: {hoursText(candidate.hoursOnDate)}.</p>}
    {evidence?.url && <p>Nguồn: <a href={evidence.url} target="_blank" rel="noopener noreferrer">{evidence.url}</a>{evidence.verifiedAt ? ` · kiểm chứng ngày ${dateVn(String(evidence.verifiedAt).slice(0, 10))}` : ''}. Nên xem lại trước chuyến đi.</p>}
  </details>;
}

/** Google map embedded with the same start, end and chosen stops; Google draws its own route. */
export function GoogleRouteMap({ plan, embedKey }) {
  const src = googleEmbedUrl(plan, embedKey);
  if (!src) return null;
  return <figure className="space-y-1">
    <iframe title="Bản đồ Google của tuyến gợi ý" src={src} width="100%" height="360" loading="lazy" allowFullScreen
      referrerPolicy="no-referrer-when-downgrade" className="w-full rounded border border-slate-200" />
    <figcaption className="text-xs text-slate-500">Bản đồ Google tự tính đường đi (có thể theo giao thông lúc xem) nên có thể khác tuyến ước tính ở trên; số km, phút và điểm gợi ý của KDrive theo tuyến OSRM.</figcaption>
  </figure>;
}

export function detourText(candidate, loop) {
  if (candidate.detourStatus !== 'VERIFIED') return candidate.detourStatus === 'NO_ROUTE' ? 'Chưa có đường ô tô kiểm chứng tới điểm này' : 'Chưa tính được quãng đi vòng';
  return loop ? `Đi và về: ${km(candidate.detourMeters)} km · khoảng ${minutes(candidate.detourSeconds)} phút`
    : `Đi vòng thêm ${km(candidate.detourMeters)} km · khoảng ${minutes(candidate.detourSeconds)} phút`;
}

/** Schematic of the routed line (no map tiles are loaded); north is up, both axes share one scale. */
export function RouteSketch({ plan, selected }) {
  const points = [plan.pickup, plan.destination, ...plan.path, ...plan.candidates];
  const lats = points.map((p) => p.latitude), lons = points.map((p) => p.longitude);
  const midLat = (Math.min(...lats) + Math.max(...lats)) / 2, scaleX = Math.cos((midLat * Math.PI) / 180);
  const minX = Math.min(...lons) * scaleX, maxX = Math.max(...lons) * scaleX, minY = Math.min(...lats), maxY = Math.max(...lats);
  const span = Math.max(maxX - minX, maxY - minY, 0.01), pad = 20, size = 300;
  const xy = (p) => [pad + ((p.longitude * scaleX - minX) / span) * (size - 2 * pad), size - pad - ((p.latitude - minY) / span) * (size - 2 * pad)];
  const line = plan.path.map((p) => xy(p).map((v) => v.toFixed(1)).join(',')).join(' ');
  const [ax, ay] = xy(plan.pickup), [bx, by] = xy(plan.destination);
  const osm = `https://www.openstreetmap.org/#map=10/${midLat.toFixed(4)}/${((Math.min(...lons) + Math.max(...lons)) / 2).toFixed(4)}`;
  return <figure className="space-y-1">
    <svg viewBox={`0 0 ${size} ${size}`} role="img" aria-label="Sơ đồ tuyến đường" className="w-full max-w-sm rounded border border-slate-200 bg-slate-50">
      {line && <polyline points={line} fill="none" stroke="#2563eb" strokeWidth="3" strokeLinejoin="round" />}
      {plan.candidates.map((c) => { const [x, y] = xy(c); return <circle key={c.locationId} cx={x} cy={y} r={selected.has(c.locationId) ? 6 : 4} fill={selected.has(c.locationId) ? '#f59e0b' : '#94a3b8'}><title>{c.name}</title></circle>; })}
      <circle cx={ax} cy={ay} r="7" fill="#16a34a"><title>{`Nhận xe: ${plan.pickup.name}`}</title></circle>
      <circle cx={bx} cy={by} r="7" fill="#dc2626"><title>{`Trả xe: ${plan.destination.name}`}</title></circle>
    </svg>
    <figcaption className="text-xs text-slate-500">Xanh lá: nhận xe · Đỏ: trả xe · Cam: điểm đã chọn. Sơ đồ theo tuyến OSRM, không phải bản đồ nền. <a href={osm} target="_blank" rel="noopener noreferrer">Xem khu vực trên OpenStreetMap</a></figcaption>
  </figure>;
}

export function TripRouteResult({ plan, selected, onToggle, onRecalculate, busy, embedKey = '' }) {
  const loop = plan.mode === 'LOOP';
  if (plan.status !== 'VERIFIED') return <div role="status" className="space-y-1">
    <p>{plan.status === 'NO_ROUTE' ? 'Chưa có tuyến ô tô kiểm chứng giữa hai chi nhánh.' : 'Dịch vụ tuyến đường đang không sẵn sàng. Hãy thử lại sau.'}</p>
    {plan.note && <p className="text-sm text-slate-600">{plan.note}</p>}
  </div>;
  const chosen = plan.stopIds.length > 0;
  return <div className="space-y-3">
    <p><strong>{loop ? `Nhận và trả tại ${plan.pickup.name}` : `${plan.pickup.name} → ${plan.destination.name}`}</strong>
      {!loop && <> · tuyến chính {km(plan.mainDistanceMeters)} km, khoảng {minutes(plan.mainDurationSeconds)} phút</>}</p>
    {plan.departure && <p>Khởi hành {plan.departure.time} ngày {dateVn(plan.departure.date)} từ {plan.pickup.name}{!chosen && plan.destinationArrival ? `; đi thẳng tới ${plan.destination.name} khoảng ${momentText(plan.destinationArrival, plan.date)}` : ''}.</p>}
    {chosen && <p>Qua {plan.stopIds.length} điểm đã chọn: <strong>{km(plan.distanceMeters)} km · khoảng {minutes(plan.durationSeconds)} phút lái xe</strong></p>}
    {chosen && (plan.schedule?.length > 0 || plan.scheduleNote) && <div>
      {plan.schedule?.length > 0 && <ol className="list-decimal pl-5 text-sm" aria-label="Lịch dự kiến các điểm đã chọn">
        {plan.schedule.map((s) => <li key={s.locationId}><strong>{s.name}</strong>: {s.arrival ? arrivalText(s.arrival, plan.date) : 'chưa tính được giờ đến'}
          {`; ${visitText(s.visitMinutes)}`}{s.leave ? `, rời đi khoảng ${momentText(s.leave, plan.date)}` : ''}</li>)}
      </ol>}
      {plan.destinationArrival && <p className="text-sm">Tới {plan.destination.name} khoảng {momentText(plan.destinationArrival, plan.date)}.</p>}
      {plan.scheduleNote && <p className="text-sm text-slate-600">{plan.scheduleNote}</p>}
      <p className="text-xs text-slate-500">Giờ dự kiến = thời gian lái xe theo OSRM + thời lượng tham quan ước tính; chưa tính chờ mở cửa, nghỉ hay giao thông.</p>
    </div>}
    <p className="text-sm text-slate-600">{plan.note} Chưa tính thời gian tham quan và giao thông thực tế. Đây chỉ là gợi ý, không phải lịch trình đã lưu.</p>
    {plan.candidates.length === 0 ? <p>Chưa có địa điểm trong danh mục nằm gần tuyến này.</p> :
      <fieldset className="space-y-2"><legend>Điểm ghé gợi ý (tối đa {MAX_TRIP_STOPS})</legend>
        {plan.candidates.map((c) => <div key={c.locationId} data-location-id={c.locationId}>
          <label className="flex items-start gap-2">
            <input type="checkbox" checked={selected.has(c.locationId)} disabled={busy || c.detourStatus !== 'VERIFIED' || (!selected.has(c.locationId) && selected.size >= MAX_TRIP_STOPS)} onChange={() => onToggle(c.locationId)} />
            <span><strong>{c.name}</strong>{c.categoryName ? ` · ${c.categoryName}` : ''}<br />
              <small>{detourText(c, loop)} · {hoursText(c.hoursOnDate)}{c.hoursOnDate?.state === 'CLOSED' ? ' — cân nhắc trước khi chọn' : ''} · {visitText(c.visitMinutes)}</small>
              {c.arrival && <><br /><small>Nếu đi thẳng từ chi nhánh nhận: {arrivalText(c.arrival, plan.date)}</small></>}</span>
          </label>
          {/* Outside the label: opening the week or following the source never ticks the stop. */}
          <div className="pl-6"><WeeklyHours candidate={c} tripDate={plan.date} /></div>
        </div>)}
        <button type="button" className="btn-secondary" disabled={busy} onClick={onRecalculate}>{busy ? 'Đang tính…' : 'Tính lại tuyến qua điểm đã chọn'}</button>
      </fieldset>}
    <GoogleRouteMap plan={plan} embedKey={embedKey} />
    {plan.path.length > 1 && <RouteSketch plan={plan} selected={selected} />}
    {plan.googleMapsUrl ? <p><a className="btn" href={plan.googleMapsUrl} target="_blank" rel="noopener noreferrer">Mở trên Google Maps</a></p>
      : loop && <p className="text-sm">Chọn ít nhất một điểm để mở tuyến vòng trên Google Maps.</p>}
    {plan.googleMapsUrl && plan.stopIds.length > MOBILE_LINK_WAYPOINTS && <p className="text-sm text-amber-800">Trình duyệt trên điện thoại chỉ nhận tối đa {MOBILE_LINK_WAYPOINTS} điểm ghé qua liên kết Google Maps; mở trên máy tính để xem đủ {plan.stopIds.length} điểm.</p>}
    <small>{plan.attribution}</small>
  </div>;
}

/** "Gợi ý lộ trình": an own booking (bookingId) or two branches and a date chosen here. */
export default function TripRoutePanel({ bookingId = null, initialPickupBranchId = '', initialReturnBranchId = '' }) {
  const manual = !bookingId;
  const branchesRequest = useApiData('/branches', manual);
  const branches = (Array.isArray(branchesRequest.data) ? branchesRequest.data : []).filter((b) => b.status === 'ACTIVE');
  // P7b: a chat link fills in both branches; the customer still picks the date and asks for the route.
  const [form, setForm] = useState({ pickupBranchId: initialPickupBranchId || '', returnBranchId: initialReturnBranchId || '', date: '', departureTime: '' });
  const [plan, setPlan] = useState(null), [selected, setSelected] = useState(new Set()), [error, setError] = useState(''), [busy, setBusy] = useState(false);
  const request = useRef(null), generation = useRef(0);
  useEffect(() => () => { generation.current++; request.current?.abort(); }, []);

  async function run(stopIds) {
    const current = ++generation.current; request.current?.abort();
    const controller = new globalThis.AbortController(); request.current = controller;
    setBusy(true); setError('');
    try {
      const next = await suggestTripRoute(manual ? { ...form, stopIds } : { bookingId, departureTime: form.departureTime, stopIds }, controller.signal);
      if (current === generation.current) { setPlan(next); setSelected(new Set(next.stopIds)); }
    } catch (failure) {
      if (current === generation.current && !controller.signal.aborted) setError(getErrorMessage(failure, failure.message || 'Chưa gợi ý được lộ trình.'));
    } finally { if (current === generation.current) setBusy(false); }
  }
  function change(key, value) { generation.current++; request.current?.abort(); setBusy(false); setPlan(null); setSelected(new Set()); setError(''); setForm((old) => ({ ...old, [key]: value })); }
  function toggle(id) { setSelected((old) => { const next = new Set(old); if (next.has(id)) next.delete(id); else next.add(id); return next; }); }
  const ordered = plan ? plan.candidates.map((c) => c.locationId).filter((id) => selected.has(id)) : [];

  return <section className="panel space-y-3" aria-label="Gợi ý lộ trình">
    <h2 className="font-semibold">Gợi ý lộ trình</h2>
    <p className="text-sm text-slate-600">Tuyến ô tô giữa chi nhánh nhận và trả, kèm điểm tham quan trong danh mục nằm gần tuyến, giờ mở cửa cả tuần và giờ đến dự kiến. Phạm vi đồ thị hiện có: Đà Nẵng, Hội An, Huế.</p>
    {manual && (branchesRequest.loading ? <p role="status">Đang tải chi nhánh…</p> : branchesRequest.error ? <p role="alert">{branchesRequest.error}</p> :
      <form className="grid gap-4 sm:grid-cols-3" aria-label="Chọn chuyến" onSubmit={(event) => { event.preventDefault(); run([]); }}>
        <Field label="Chi nhánh nhận"><select required value={form.pickupBranchId} onChange={(e) => change('pickupBranchId', e.target.value)}><option value="">Chọn</option>{branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</select></Field>
        <Field label="Chi nhánh trả"><select required value={form.returnBranchId} onChange={(e) => change('returnBranchId', e.target.value)}><option value="">Chọn</option>{branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</select></Field>
        <Field label="Ngày đi"><input type="date" required value={form.date} onChange={(e) => change('date', e.target.value)} /></Field>
        <div className="sm:col-span-3"><Field label="Giờ khởi hành (không bắt buộc, để xem giờ đến từng điểm)"><input type="time" value={form.departureTime} onChange={(e) => change('departureTime', e.target.value)} /></Field></div>
        <button type="submit" className="btn sm:col-span-3" disabled={busy}>{busy && !plan ? 'Đang gợi ý…' : 'Xem gợi ý lộ trình'}</button>
      </form>)}
    {!manual && <div className="grid gap-2">
      <Field label="Giờ khởi hành ngày nhận xe (không bắt buộc, để xem giờ đến từng điểm)"><input type="time" value={form.departureTime} onChange={(e) => change('departureTime', e.target.value)} /></Field>
      {!plan && <button type="button" className="btn" disabled={busy} onClick={() => run([])}>{busy ? 'Đang gợi ý…' : 'Xem gợi ý lộ trình cho chuyến này'}</button>}
    </div>}
    {error && <p role="alert">{error}</p>}
    <div aria-live="polite">{plan && <TripRouteResult plan={plan} selected={selected} busy={busy} embedKey={googleEmbedKey()} onToggle={toggle} onRecalculate={() => run(ordered)} />}</div>
  </section>;
}
