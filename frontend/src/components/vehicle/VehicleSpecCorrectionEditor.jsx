import { useRef, useState } from "react";
import apiClient from "../../api/client";
import { useApiData } from "../../hooks/useApiData";
import useConfirmAction from "../../hooks/useConfirmAction";
import { getErrorMessage } from "../../utils/roles";
import { Field, Notice } from "../common/PageKit";

const fields = [
  ["plate", "Biển số"], ["brandId", "Hãng xe"], ["categoryId", "Loại xe"],
  ["seats", "Số chỗ"], ["transmission", "Hộp số"],
];
const timeFormat = new Intl.DateTimeFormat("vi-VN", {
  timeZone: "Asia/Ho_Chi_Minh", dateStyle: "short", timeStyle: "medium",
});

export default function VehicleSpecCorrectionEditor({ vehicle, brands, categories, active, busy, setBusy, onSaved }) {
  const [draft, setDraft] = useState(() => ({ ...vehicle, reason: "" }));
  const [error, setError] = useState("");
  const pending = useRef(false);
  const { confirm, confirmation } = useConfirmAction();
  const history = useApiData(`/admin/vehicles/${encodeURIComponent(vehicle.id)}/spec-corrections`, active);
  const options = { brandId: brands, categoryId: categories, transmission: [{ id: "AUTO", name: "Tự động" }, { id: "MANUAL", name: "Số sàn" }] };
  function display(key, value) { return options[key]?.find(item => item.id === value)?.name || String(value ?? "—"); }

  async function save(event) {
    event.preventDefault();
    if (busy || pending.current) return;
    if (!draft.reason.trim()) { setError("Vui lòng ghi lý do đính chính."); return; }
    const payload = Object.fromEntries(fields.map(([key]) => [key, key === "seats" ? Number(draft[key]) : draft[key]]));
    payload.reason = draft.reason.trim();
    payload.expectedVersion = vehicle.version;
    pending.current = true;
    setBusy(true);
    setError("");
    try {
      if (!(await confirm(`Đính chính thông số xe ${vehicle.name} (${vehicle.plate})? Lý do: ${payload.reason}`))) return;
      const { data } = await apiClient.post(`/admin/vehicles/${encodeURIComponent(vehicle.id)}/spec-correction`, payload);
      setDraft({ ...data, reason: "" });
      history.reload();
      onSaved(data);
    } catch (failure) {
      setError(getErrorMessage(failure, "Không thể đính chính thông số xe."));
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  return <div className="space-y-4">
    {confirmation}
    {error ? <Notice error>{error}</Notice> : null}
    <form aria-label="Đính chính thông số xe" className="panel space-y-4" onSubmit={save}>
      <h2 className="text-lg font-semibold">Đính chính thông số</h2>
      <p className="text-sm text-slate-600">Đối chiếu giấy đăng ký xe và ghi rõ lý do. Xe còn đơn chưa kết thúc không thể đính chính.</p>
      {fields.map(([key, label]) => <Field key={key} label={`${label} đính chính`}>
        {options[key] ? <select required disabled={busy} value={draft[key] || ""} onChange={event => setDraft(current => ({ ...current, [key]: event.target.value }))}>
          <option value="">Chọn {label.toLowerCase()}…</option>
          {options[key].map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select> : <input required disabled={busy} type={key === "seats" ? "number" : "text"} min={key === "seats" ? 2 : undefined} max={key === "seats" ? 9 : undefined} maxLength={key === "plate" ? 20 : undefined} value={draft[key] ?? ""} onChange={event => setDraft(current => ({ ...current, [key]: event.target.value }))} />}
      </Field>)}
      <Field label="Lý do đính chính"><textarea required maxLength={500} disabled={busy} value={draft.reason} onChange={event => setDraft(current => ({ ...current, reason: event.target.value }))} /></Field>
      <button className="btn" disabled={busy}>{busy ? "Đang xử lý..." : "Lưu đính chính"}</button>
    </form>
    <section className="panel space-y-3" aria-label="Lịch sử đính chính">
      <h2 className="font-semibold">Lịch sử đính chính</h2>
      {history.loading ? <p>Đang tải lịch sử...</p> : history.error ? <><Notice error>{history.error}</Notice><button type="button" className="btn-secondary" onClick={history.reload}>Tải lại lịch sử</button></> : (history.data || []).length ? <ol className="space-y-4">
        {history.data.map((entry, index) => <li key={`${entry.at}-${index}`} className="border-t pt-3 text-sm">
          <p>{timeFormat.format(new Date(entry.at))} · {entry.actorName || entry.actorId}</p>
          <p className="whitespace-pre-wrap break-words">{entry.reason}</p>
          <ul>{fields.filter(([key]) => entry.before[key] !== entry.after[key]).map(([key, label]) => <li key={key}>{label}: {display(key, entry.before[key])} → {display(key, entry.after[key])}</li>)}</ul>
        </li>)}
      </ol> : <p className="text-sm text-slate-500">Chưa có đính chính.</p>}
    </section>
  </div>;
}
