import { useEffect, useRef, useState } from "react";
import apiClient from "../../api/client";
import useConfirmAction from "../../hooks/useConfirmAction";
import { getErrorMessage } from "../../utils/roles";
import { Field, Notice } from "../common/PageKit";

// NV7 (user decision 21/12/2026): a car is rented only while its inspection and insurance cover the whole trip.
export const DOCUMENT_STATE_LABELS = {
  MISSING: "Chưa nhập hạn",
  EXPIRED: "Đã hết hạn",
  EXPIRING: "Sắp hết hạn (≤ 30 ngày)",
  OK: "Còn hạn",
};
const timeFormat = new Intl.DateTimeFormat("vi-VN", { timeZone: "Asia/Ho_Chi_Minh", day: "2-digit", month: "2-digit", year: "numeric" });
// Expiry is a calendar day (no time zone): show the stored yyyy-MM-dd as dd/MM/yyyy.
export const formatDay = (value) => (value ? value.split("-").reverse().join("/") : "—");

export function VehicleDocumentsOverview({ request, onPick }) {
  const rows = (request.data || []).filter((row) => row.state !== "OK");
  return <section className="panel space-y-3" aria-label="Hạn đăng kiểm và bảo hiểm">
    <h2 className="font-semibold">Hạn đăng kiểm và bảo hiểm</h2>
    {request.loading ? <p>Đang tải hạn giấy tờ...</p> : request.error ? <>
      <Notice error>{request.error}</Notice>
      <button type="button" className="btn-secondary" onClick={request.reload}>Tải lại hạn giấy tờ</button>
    </> : rows.length ? <ul className="space-y-2 text-sm">
      {rows.map((row) => <li key={row.id} className="flex flex-wrap items-center gap-2 border-t pt-2">
        <strong>{row.name}</strong><span>{row.plate}</span>
        <span className={row.state === "EXPIRING" ? "text-amber-700" : "text-red-700"}>{DOCUMENT_STATE_LABELS[row.state]}</span>
        {row.state !== "MISSING" ? <span>Đăng kiểm {formatDay(row.inspectionExpiresOn)} · Bảo hiểm {formatDay(row.insuranceExpiresOn)}</span> : null}
        <button type="button" className="btn-secondary" onClick={() => onPick(row.id)}>Cập nhật hạn</button>
      </li>)}
    </ul> : <p className="text-sm text-slate-500">Tất cả xe còn hạn đăng kiểm và bảo hiểm trên 30 ngày.</p>}
  </section>;
}

// `affected` lives in the page: saving reloads the vehicle list, which remounts this editor.
export default function VehicleDocumentsEditor({ vehicle, documents, affected, busy, setBusy, onSaved }) {
  const [inspection, setInspection] = useState(documents?.inspectionExpiresOn || "");
  const [insurance, setInsurance] = useState(documents?.insuranceExpiresOn || "");
  const [error, setError] = useState("");
  const pending = useRef(false);
  const touched = useRef(false);
  const { confirm, confirmation } = useConfirmAction();
  // The overview may arrive after the tab opens; fill the dates once, never over what Admin is typing.
  useEffect(() => {
    if (touched.current || !documents) return;
    setInspection(documents.inspectionExpiresOn || "");
    setInsurance(documents.insuranceExpiresOn || "");
  }, [documents]);

  async function save(event) {
    event.preventDefault();
    if (busy || pending.current) return;
    if (!inspection || !insurance) { setError("Vui lòng nhập đủ hạn đăng kiểm và hạn bảo hiểm."); return; }
    const payload = { inspectionExpiresOn: inspection, insuranceExpiresOn: insurance, expectedVersion: vehicle.version };
    pending.current = true;
    setBusy(true);
    setError("");
    try {
      if (!(await confirm(`Lưu hạn giấy tờ của xe ${vehicle.name} (${vehicle.plate}): đăng kiểm đến ${formatDay(inspection)}, bảo hiểm đến ${formatDay(insurance)}?`))) return;
      const { data } = await apiClient.put(`/admin/vehicles/${encodeURIComponent(vehicle.id)}/documents`, payload);
      onSaved(data.vehicle, data.affected || []);
    } catch (failure) {
      setError(getErrorMessage(failure, "Không thể lưu hạn giấy tờ xe."));
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  return <div className="space-y-4">
    {confirmation}
    {error ? <Notice error>{error}</Notice> : null}
    <form aria-label="Hạn giấy tờ xe" className="panel space-y-4" onSubmit={save}>
      <h2 className="text-lg font-semibold">Hạn đăng kiểm và bảo hiểm</h2>
      <p className="text-sm text-slate-600">
        Xe chỉ được báo giá, đặt, xác nhận và bàn giao khi cả hai hạn còn hiệu lực đến hết ngày trả xe. Trả xe và hoàn tất đơn đang thuê không bị chặn.
      </p>
      <p className="text-sm">Trạng thái: <strong>{DOCUMENT_STATE_LABELS[documents?.state || "MISSING"]}</strong></p>
      <Field label="Hạn đăng kiểm"><input type="date" required disabled={busy} value={inspection} onChange={(event) => { touched.current = true; setInspection(event.target.value); }} /></Field>
      <Field label="Hạn bảo hiểm bắt buộc"><input type="date" required disabled={busy} value={insurance} onChange={(event) => { touched.current = true; setInsurance(event.target.value); }} /></Field>
      <button className="btn" disabled={busy}>{busy ? "Đang xử lý..." : "Lưu hạn giấy tờ"}</button>
    </form>
    {affected ? <section className="panel space-y-2" aria-label="Đơn bị ảnh hưởng bởi hạn giấy tờ">
      {affected.length ? <>
        <Notice error>{`Có ${affected.length} đơn trả xe sau hạn mới. Các đơn này sẽ không xác nhận hoặc bàn giao được; nhân viên cần liên hệ khách để xử lý.`}</Notice>
        <ul className="text-sm space-y-1">
          {affected.map((item) => <li key={item.bookingId}>Đơn {item.bookingId} · {item.status === "PENDING" ? "Đang giữ chỗ" : "Đã xác nhận"} · {timeFormat.format(new Date(item.startAt))} – {timeFormat.format(new Date(item.endAt))}</li>)}
        </ul>
      </> : <p className="text-sm text-slate-600">Không có đơn nào bị ảnh hưởng bởi hạn mới.</p>}
    </section> : null}
  </div>;
}
