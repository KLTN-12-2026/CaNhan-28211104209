import { useEffect, useRef, useState } from "react";
import { Link } from "react-router-dom";
import apiClient from "../../api/client";
import { useApiData } from "../../hooks/useApiData";
import { useAuth } from "../../context/AuthContext";
import { dateTime, Field, Notice } from "../common/PageKit";
import { getErrorMessage } from "../../utils/roles";

/** NV3 (21/12/2026): condition photos of a car — six angles, taken by Staff, answered by the customer before handover. */
export const CONDITION_SLOTS = [
  ["FRONT", "Phía trước"], ["BACK", "Phía sau"], ["LEFT", "Bên trái"],
  ["RIGHT", "Bên phải"], ["INTERIOR", "Nội thất"], ["DASHBOARD", "Đồng hồ km/xăng"],
];
export const CONDITION_KINDS = {
  VEHICLE: "Ảnh kiểm tra tại chi nhánh",
  HANDOVER: "Ảnh lúc giao xe",
  RETURN: "Ảnh lúc nhận trả xe",
};
const slotLabel = (slot) => CONDITION_SLOTS.find(([id]) => id === slot)?.[1] || slot;

function ConditionImage({ url, label }) {
  const [image, setImage] = useState("");
  const [error, setError] = useState("");
  useEffect(() => {
    let active = true, objectUrl;
    const controller = new window.AbortController();
    apiClient.get(url, { responseType: "blob", signal: controller.signal })
      .then(({ data }) => { if (active) { objectUrl = window.URL.createObjectURL(data); setImage(objectUrl); } })
      .catch(() => { if (active) setError("Không tải được ảnh."); });
    return () => { active = false; controller.abort(); if (objectUrl) window.URL.revokeObjectURL(objectUrl); };
  }, [url]);
  return (
    <figure className="space-y-1">
      {error ? <p role="alert" className="text-sm text-red-700">{error}</p>
        : image ? <a href={image} target="_blank" rel="noreferrer"><img className="aspect-[4/3] w-full rounded-lg object-cover" src={image} alt={`Ảnh hiện trạng: ${label}`} /></a>
          : <p className="text-sm text-slate-500">Đang tải ảnh…</p>}
      <figcaption className="text-xs text-slate-600">{label}</figcaption>
    </figure>
  );
}

/** One set: when, where, the note and the six photos. `photoUrl(slot)` gives the API path of each photo. */
export function ConditionPhotoSet({ title, set, photoUrl, branchName }) {
  if (!set) return null;
  return (
    <section className="space-y-3" aria-label={title}>
      <div>
        <h3 className="font-semibold">{title}</h3>
        <p className="text-sm text-slate-600">
          {CONDITION_KINDS[set.kind] || "Ảnh hiện trạng"} · {dateTime(set.takenAt)}
          {branchName ? ` · ${branchName(set.branchId)}` : ""}
          {set.takenBy ? ` · ${set.takenBy}` : ""}
          {set.revision ? ` · Lần chụp ${set.revision}` : ""}
        </p>
        <p className="mt-1 text-sm" data-testid="condition-note">{set.note ? `Ghi chú: ${set.note}` : "Không ghi nhận vết trầy xước."}</p>
      </div>
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
        {set.slots.map((slot) => (
          <ConditionImage key={`${set.takenAt}-${slot}`} url={photoUrl(slot)} label={slotLabel(slot)} />
        ))}
      </div>
    </section>
  );
}

/** Staff form: six required photos and an optional note, sent in one request. */
export function ConditionPhotoUpload({ url, title, hint, onSaved }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  async function submit(event) {
    event.preventDefault();
    if (inFlight.current) return;
    inFlight.current = true;
    const form = event.currentTarget;
    setBusy(true); setError("");
    try {
      // The client defaults to JSON; let the browser set the multipart boundary (same as the licence photos).
      await apiClient.post(url, new FormData(form), { headers: { "Content-Type": undefined } });
      form.reset();
      onSaved?.();
    } catch (uploadError) {
      setError(getErrorMessage(uploadError, "Không lưu được ảnh hiện trạng."));
    } finally { inFlight.current = false; setBusy(false); }
  }
  return (
    <form className="space-y-3 rounded-lg border border-slate-200 p-4" onSubmit={submit} aria-label={title}>
      <h3 className="font-semibold">{title}</h3>
      {hint ? <p className="text-sm text-slate-600">{hint}</p> : null}
      <div className="grid gap-3 sm:grid-cols-2">
        {CONDITION_SLOTS.map(([slot, label]) => (
          <Field key={slot} label={`Ảnh ${label.toLowerCase()}`}>
            <input type="file" name={slot.toLowerCase()} accept="image/jpeg,image/png" capture="environment" required disabled={busy} />
          </Field>
        ))}
      </div>
      <Field label="Ghi chú vết trầy xước, móp (nếu có)">
        <textarea name="note" maxLength={1000} disabled={busy} />
      </Field>
      {error ? <Notice error>{error}</Notice> : null}
      <button className="btn" disabled={busy}>{busy ? "Đang lưu ảnh…" : "Lưu 6 ảnh hiện trạng"}</button>
    </form>
  );
}

/** Vehicle detail page: signed-in users see the car's current condition (user decision 21/12/2026). */
export function VehicleConditionPanel({ vehicleId, branchName }) {
  const { user } = useAuth();
  const path = `/vehicles/${encodeURIComponent(vehicleId)}/condition`;
  const request = useApiData(path, Boolean(user));
  return (
    <section className="panel lg:col-span-2" aria-labelledby="vehicle-condition-title">
      <h2 id="vehicle-condition-title" className="mb-4 text-lg font-semibold">Ảnh hiện trạng xe</h2>
      {!user ? (
        <p className="text-sm text-slate-600" data-testid="condition-login">
          <Link className="font-semibold underline" to="/login">Đăng nhập</Link> để xem ảnh hiện trạng thực tế của xe trước khi đặt.
        </p>
      ) : request.error ? <Notice error>{request.error}</Notice>
        : request.loading ? <p className="text-sm text-slate-500">Đang tải ảnh hiện trạng…</p>
          : request.data?.current ? (
            <ConditionPhotoSet title="Hiện trạng gần nhất" set={request.data.current} photoUrl={(slot) => `${path}/${slot}`} branchName={branchName} />
          ) : <p className="text-sm text-slate-600" data-testid="condition-empty">Xe chưa có ảnh hiện trạng. Chi nhánh sẽ chụp và gửi bạn xác nhận trước khi giao xe.</p>}
    </section>
  );
}

/** Staff fleet card: photograph an idle car at their branch. */
export function FleetConditionUpload({ vehicle, onSaved }) {
  const [open, setOpen] = useState(false);
  const [saved, setSaved] = useState(false);
  return (
    <div className="w-full">
      <button type="button" className="btn-secondary" aria-expanded={open} onClick={() => { setOpen(!open); setSaved(false); }}>
        {open ? "Đóng chụp ảnh" : "Chụp ảnh hiện trạng"}
      </button>
      {saved ? <p className="mt-2 text-sm text-teal-800" role="status">Đã lưu ảnh hiện trạng của {vehicle.name}.</p> : null}
      {open ? (
        <div className="mt-3">
          <ConditionPhotoUpload
            url={`/vehicles/${encodeURIComponent(vehicle.id)}/condition`}
            title={`Ảnh hiện trạng ${vehicle.name}`}
            hint="Chụp khi xe đang ở chi nhánh, không trong chuyến thuê. Bộ ảnh mới thay bộ đang hiển thị cho khách."
            onSaved={() => { setOpen(false); setSaved(true); onSaved?.(); }}
          />
        </div>
      ) : null}
    </div>
  );
}

/** Customer answers the latest set before handover; a difference needs a note (user decision 21/12/2026). */
function ConditionAnswer({ bookingId, revision, onAnswered }) {
  const [agreed, setAgreed] = useState("");
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  async function submit(event) {
    event.preventDefault();
    if (!agreed || inFlight.current) return;
    inFlight.current = true;
    setBusy(true); setError("");
    try {
      await apiClient.post(`/bookings/${encodeURIComponent(bookingId)}/condition-response`, { revision, agreed: agreed === "yes", note: agreed === "yes" ? null : note });
      onAnswered?.();
    } catch (answerError) {
      setError(getErrorMessage(answerError, "Không gửi được phản hồi."));
    } finally { inFlight.current = false; setBusy(false); }
  }
  return (
    <form className="space-y-3 rounded-lg border border-amber-300 bg-amber-50 p-4" onSubmit={submit} aria-label="Xác nhận hiện trạng xe">
      <p className="font-semibold">Xem kỹ 6 ảnh và xác nhận hiện trạng xe. Chi nhánh chỉ giao xe sau khi bạn phản hồi.</p>
      <label className="flex gap-2 text-sm"><input type="radio" name="answer" value="yes" checked={agreed === "yes"} onChange={() => setAgreed("yes")} disabled={busy} /> Đúng hiện trạng xe</label>
      <label className="flex gap-2 text-sm"><input type="radio" name="answer" value="no" checked={agreed === "no"} onChange={() => setAgreed("no")} disabled={busy} /> Có điểm khác biệt</label>
      {agreed === "no" ? (
        <Field label="Điểm khác biệt so với xe thực tế">
          <textarea required maxLength={1000} value={note} onChange={(event) => setNote(event.target.value)} disabled={busy} />
        </Field>
      ) : null}
      {error ? <Notice error>{error}</Notice> : null}
      <button className="btn" disabled={busy || !agreed}>Gửi phản hồi</button>
    </form>
  );
}

function responseText(response) {
  if (!response) return null;
  return response.agreed
    ? `Khách xác nhận đúng hiện trạng lúc ${dateTime(response.at)}.`
    : `Khách báo khác biệt lúc ${dateTime(response.at)}: ${response.note}`;
}

/** Booking page: the set taken for this booking, the customer's answer, Staff's upload form and the handover/return copies. */
export function BookingConditionPanel({ booking, role, onChanged, branchName }) {
  const path = `/bookings/${encodeURIComponent(booking.id)}/condition`;
  const request = useApiData(`${path}?v=${booking.version}`);
  const data = request.data;
  if (request.loading && !data) return <section className="panel"><p className="text-sm text-slate-500">Đang tải ảnh hiện trạng…</p></section>;
  if (request.error) return <section className="panel"><Notice error>{request.error}</Notice></section>;
  if (!data) return null;
  const pending = data.pending;
  const reload = () => { request.reload(); onChanged?.(); };
  const pendingTitle = pending?.kind === "RETURN" ? "Ảnh nhận trả (chờ hoàn tất nhận xe)" : "Ảnh hiện trạng trước khi giao";
  const staffUpload = role === "STAFF" && (booking.status === "CONFIRMED" || booking.status === "IN_PROGRESS");
  const showPending = pending && !(pending.kind === "HANDOVER" && data.handover) && !(pending.kind === "RETURN" && data.returned);
  const nothing = !showPending && !data.handover && !data.returned && !staffUpload;
  if (nothing && !["CONFIRMED", "IN_PROGRESS"].includes(booking.status)) return null;
  return (
    <section className="panel space-y-5" aria-labelledby="booking-condition-title" data-testid="booking-condition">
      <h2 id="booking-condition-title" className="text-lg font-semibold">Ảnh hiện trạng xe</h2>
      {booking.status === "CONFIRMED" && !pending && data.required ? (
        <p className="text-sm text-slate-600" data-testid="condition-waiting">
          {role === "USER" ? "Chi nhánh sẽ chụp 6 ảnh hiện trạng khi xe sẵn sàng; bạn xác nhận ảnh trước khi nhận xe." : "Chưa có ảnh hiện trạng cho đơn này. Cần chụp đủ 6 ảnh và khách xác nhận trước khi giao xe."}
        </p>
      ) : null}
      {showPending ? (
        <>
          <ConditionPhotoSet title={pendingTitle} set={pending} photoUrl={(slot) => `${path}/pending/${slot}`} branchName={branchName} />
          {pending.kind === "HANDOVER" ? (
            pending.response ? <p className="text-sm font-medium text-teal-800" data-testid="condition-response">{responseText(pending.response)}</p>
              : role === "USER" && data.awaitingResponse ? <ConditionAnswer bookingId={booking.id} revision={pending.revision} onAnswered={reload} />
                : <p className="text-sm text-amber-800" data-testid="condition-awaiting">Khách chưa xác nhận lần chụp này. Chưa giao được xe.</p>
          ) : null}
          {pending.previous?.length ? (
            <details className="text-sm"><summary>Phản hồi các lần chụp trước ({pending.previous.length})</summary>
              <ul className="mt-2 list-disc pl-5">{pending.previous.map((item) => <li key={`${item.revision}-${item.at}`}>Lần {item.revision}: {responseText(item)}</li>)}</ul>
            </details>
          ) : null}
        </>
      ) : null}
      {staffUpload ? (
        <ConditionPhotoUpload
          url={`/bookings/${encodeURIComponent(booking.id)}/condition-photos`}
          title={booking.status === "CONFIRMED" ? (pending ? "Chụp lại ảnh trước khi giao" : "Chụp ảnh trước khi giao") : "Chụp ảnh khi nhận trả"}
          hint={booking.status === "CONFIRMED"
            ? "Chi nhánh nhận chụp khi xe đã ở chi nhánh. Chụp lại sẽ cần khách xác nhận lại."
            : "Chi nhánh trả chụp trước khi bấm nhận trả. Bộ ảnh thành hiện trạng mới của xe khi nhận trả thành công."}
          onSaved={reload}
        />
      ) : null}
      {data.handover ? (
        <details open={!data.returned}><summary className="cursor-pointer font-semibold">Ảnh lúc giao xe</summary>
          <div className="mt-3 space-y-2">
            <ConditionPhotoSet title="Biên bản giao xe" set={data.handover} photoUrl={(slot) => `${path}/handover/${slot}`} branchName={branchName} />
            {data.handover.response ? <p className="text-sm">{responseText(data.handover.response)}</p> : null}
          </div>
        </details>
      ) : null}
      {data.returned ? (
        <details open><summary className="cursor-pointer font-semibold">Ảnh lúc nhận trả xe</summary>
          <div className="mt-3"><ConditionPhotoSet title="Biên bản nhận trả" set={data.returned} photoUrl={(slot) => `${path}/return/${slot}`} branchName={branchName} /></div>
        </details>
      ) : null}
    </section>
  );
}
