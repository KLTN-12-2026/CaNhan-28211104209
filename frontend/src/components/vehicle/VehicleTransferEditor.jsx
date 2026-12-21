import { useRef, useState } from "react";
import apiClient from "../../api/client";
import { useApiData } from "../../hooks/useApiData";
import useConfirmAction from "../../hooks/useConfirmAction";
import { getErrorMessage } from "../../utils/roles";
import { Field, Notice } from "../common/PageKit";

// NV6 (user decision 21/12/2026): only Admin records that a car now stands at another branch, with a reason.
const timeFormat = new Intl.DateTimeFormat("vi-VN", {
  timeZone: "Asia/Ho_Chi_Minh", dateStyle: "short", timeStyle: "medium",
});

export default function VehicleTransferEditor({ vehicle, branches, active, busy, setBusy, onSaved }) {
  const [target, setTarget] = useState("");
  const [reason, setReason] = useState("");
  const [error, setError] = useState("");
  const pending = useRef(false);
  const { confirm, confirmation } = useConfirmAction();
  const history = useApiData(`/admin/vehicles/${encodeURIComponent(vehicle.id)}/transfers`, active);
  const branchName = (id) => branches.find((branch) => branch.id === id)?.name || id;
  const choices = branches.filter((branch) => branch.status === "ACTIVE" && branch.id !== vehicle.currentBranchId);

  async function save(event) {
    event.preventDefault();
    if (busy || pending.current) return;
    if (!target) { setError("Vui lòng chọn chi nhánh đích."); return; }
    if (!reason.trim()) { setError("Vui lòng ghi lý do điều chuyển."); return; }
    const payload = { toBranchId: target, reason: reason.trim(), expectedVersion: vehicle.version };
    pending.current = true;
    setBusy(true);
    setError("");
    try {
      if (!(await confirm(`Ghi nhận xe ${vehicle.name} (${vehicle.plate}) đã chuyển từ ${branchName(vehicle.currentBranchId)} tới ${branchName(target)}? Lý do: ${payload.reason}`))) return;
      const { data } = await apiClient.post(`/admin/vehicles/${encodeURIComponent(vehicle.id)}/transfer`, payload);
      setTarget("");
      setReason("");
      history.reload();
      onSaved(data);
    } catch (failure) {
      setError(getErrorMessage(failure, "Không thể điều chuyển xe."));
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  return <div className="space-y-4">
    {confirmation}
    {error ? <Notice error>{error}</Notice> : null}
    <form aria-label="Điều chuyển xe" className="panel space-y-4" onSubmit={save}>
      <h2 className="text-lg font-semibold">Điều chuyển xe</h2>
      <p className="text-sm text-slate-600">
        Ghi nhận khi xe đã thực sự tới chi nhánh mới. Xe đang thuê, còn đơn đã xác nhận, đang giữ chỗ hoặc còn ngày giữ sau trả sớm thì chưa điều chuyển được.
      </p>
      <p className="text-sm">Chi nhánh hiện tại: <strong>{branchName(vehicle.currentBranchId)}</strong></p>
      <Field label="Chi nhánh đích">
        <select required disabled={busy} value={target} onChange={(event) => setTarget(event.target.value)}>
          <option value="">Chọn chi nhánh…</option>
          {choices.map((branch) => <option key={branch.id} value={branch.id}>{branch.name}</option>)}
        </select>
      </Field>
      <Field label="Lý do điều chuyển"><textarea required maxLength={500} disabled={busy} value={reason} onChange={(event) => setReason(event.target.value)} /></Field>
      <button className="btn" disabled={busy}>{busy ? "Đang xử lý..." : "Lưu điều chuyển"}</button>
    </form>
    <section className="panel space-y-3" aria-label="Lịch sử điều chuyển">
      <h2 className="font-semibold">Lịch sử điều chuyển</h2>
      {history.loading ? <p>Đang tải lịch sử...</p> : history.error ? <><Notice error>{history.error}</Notice><button type="button" className="btn-secondary" onClick={history.reload}>Tải lại lịch sử</button></> : (history.data || []).length ? <ol className="space-y-4">
        {history.data.map((entry, index) => <li key={`${entry.at}-${index}`} className="border-t pt-3 text-sm">
          <p>{timeFormat.format(new Date(entry.at))} · {entry.actorName || entry.actorId}</p>
          <p>{branchName(entry.fromBranchId)} → {branchName(entry.toBranchId)}</p>
          <p className="whitespace-pre-wrap break-words">{entry.reason}</p>
        </li>)}
      </ol> : <p className="text-sm text-slate-500">Chưa có điều chuyển.</p>}
    </section>
  </div>;
}
