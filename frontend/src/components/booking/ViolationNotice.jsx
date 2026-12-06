import { useRef, useState } from "react";
import { Link } from "react-router-dom";
import { Field, Notice, money, dateTime, dateOnly } from "../common/PageKit";
import { finePaymentLabels } from "../../utils/uiLabels";
import { recordFinePayment, resendViolationNotice } from "../../api/violationNotices";
import { getErrorMessage } from "../../utils/roles";
import { useApiData } from "../../hooks/useApiData";

export function FineFields() {
  return <fieldset className="grid gap-3 sm:col-span-2 sm:grid-cols-2">
    <legend className="font-semibold">Thông báo vi phạm</legend>
    {[["noticeNumber", "Số biên bản/thông báo"], ["issuingAuthority", "Cơ quan ra thông báo"], ["violationAct", "Hành vi vi phạm"]].map(([name,label]) =>
      <Field key={name} label={label}><input name={name} required maxLength={1500} /></Field>)}
    <Field label="Mức phạt (VND)"><input name="fineAmount" type="number" min="1" step="1" required /></Field>
    <Field label="Hạn nộp"><input name="fineDueDate" type="date" required /></Field>
  </fieldset>;
}

export function FineDetails({ incident }) {
  const f = incident.fine;
  return <div className="my-3 space-y-1 text-sm" aria-label="Thông báo vi phạm">
    <p className="font-semibold">Thông báo {f.noticeNumber} · {f.issuingAuthority}</p>
    <p>{f.violationAct} · {money(f.fineAmount)}</p>
    <p>Hạn nộp: {dateOnly(f.fineDueDate)} · {finePaymentLabels[f.paymentStatus] || "Chưa rõ trạng thái"}</p>
    {f.paymentEvidence ? <p>Căn cứ nộp: {f.paymentEvidence}</p> : null}
    <p>Khách tự nộp phạt; không tự khấu trừ tiền cọc.</p>
  </div>;
}

export function FineActions({ incident, area, onChange }) {
  const [busy,setBusy] = useState(false);
  const pending = useRef(false);
  const [error,setError] = useState("");
  const [notice,setNotice] = useState("");
  async function submit(event, resend = false) {
    event.preventDefault();
    if (pending.current) return;
    const form = resend ? null : new FormData(event.currentTarget);
    pending.current = true; setBusy(true); setError(""); setNotice("");
    try {
      if (resend) {
        await resendViolationNotice(incident.id, incident.version);
        setNotice("Đã yêu cầu gửi lại. Kiểm tra trạng thái email bên dưới.");
      } else {
        await recordFinePayment(incident.id, { version: incident.version, next: form.get("next"), evidence: form.get("evidence") });
        setNotice("Đã ghi nhận nộp phạt.");
      }
      onChange();
    } catch (failure) { setError(getErrorMessage(failure, "Không thể cập nhật thông báo.")); }
    finally { pending.current = false; setBusy(false); }
  }
  return <div className="space-y-3 border-t pt-3">
    {error ? <Notice error>{error}</Notice> : null}
    {notice ? <Notice>{notice}</Notice> : null}
    <p className="text-sm">{incident.fine.emailSentAt ? `Email đã gửi: ${dateTime(incident.fine.emailSentAt)}` : "Email chưa gửi thành công"}</p>
    {!incident.fine.emailSentAt ? <button className="btn-secondary" disabled={busy} onClick={event => submit(event,true)}>Gửi lại thông báo</button> : null}
    {incident.fine.paymentStatus === "UNPAID" && incident.status === "OPEN" ? <form className="grid gap-3" onSubmit={submit}>
      <Field label="Ghi nhận nộp phạt"><select name="next"><option value="CUSTOMER_PAID">Khách đã nộp</option>{area === "admin" ? <option value="COMPANY_PAID">Công ty nộp thay (sau hạn nộp)</option> : null}</select></Field>
      <Field label="Căn cứ nộp phạt"><input name="evidence" required maxLength={1500} /></Field>
      <button className="btn-secondary" disabled={busy}>Lưu trạng thái nộp phạt</button>
    </form> : null}
  </div>;
}

export function MyViolationNotices() {
  const request = useApiData("/incidents/my-violations");
  return <section className="panel mb-5 space-y-3" aria-label="Thông báo vi phạm của tôi">
    <h2 className="text-lg font-semibold">Thông báo vi phạm</h2>
    {request.loading ? <p role="status">Đang tải thông báo...</p> : request.error ? <Notice error>{request.error}<button className="btn-secondary" onClick={request.reload}>Thử tải lại thông báo</button></Notice> : request.data?.length ? request.data.map(({incident,vehicleName,vehicleId}) =>
      <article className="rounded-xl border p-4" key={incident.id}>
        <p>{vehicleName || vehicleId} · <Link to={`/user/bookings/${encodeURIComponent(incident.bookingId)}`}>Đơn {incident.bookingId}</Link></p>
        <p>{dateTime(incident.occurredAt)} · {incident.description}</p>
        <FineDetails incident={incident} />
      </article>) : <p>Chưa có thông báo vi phạm.</p>}
  </section>;
}
