import { useRef, useState } from "react";
import { Link } from "react-router-dom";
import { Field, Notice, money, dateTime, dateOnly } from "../common/PageKit";
import { useApiData } from "../../hooks/useApiData";
import { getErrorMessage } from "../../utils/roles";
import { incidentStatusLabels } from "../../utils/uiLabels";
import { recordClaimPayment, resendClaim } from "../../api/compensationClaims";

export function ClaimDetails({ incident }) {
  const claim = incident.claim;
  if (!claim || (!claim.dueDate && !claim.paymentStatus)) return null;
  return <div className="my-3 space-y-1 text-sm" aria-label="Chi tiết bồi thường">
    <p>Yêu cầu bồi thường: {money(incident.requestedAmount)}</p>
    <p>Căn cứ: {incident.responsibilityBasis}</p>
    {claim.dueDate ? <p>Hạn trả: {dateOnly(claim.dueDate)}</p> : null}
    <p>{claim.paymentStatus === "CUSTOMER_PAID" ? "Khách đã trả" : claim.paymentStatus === "WAIVED" ? "Đã miễn" : "Chưa trả"}</p>
    {claim.paymentEvidence ? <p>Căn cứ xử lý: {claim.paymentEvidence}</p> : null}
    {claim.settledAt ? <p>Ghi nhận lúc: {dateTime(claim.settledAt)}</p> : null}
  </div>;
}

export function ClaimActions({ incident, area, onChange }) {
  const pending = useRef(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const unsettled = incident.requestedAmount > 0 && ["ASSESSED", "CLAIMED", "DISPUTED"].includes(incident.status) && !incident.claim?.paymentStatus;
  async function submit(event, retry = false) {
    event.preventDefault();
    if (pending.current) return;
    const form = retry ? null : new FormData(event.currentTarget);
    pending.current = true; setBusy(true); setError(""); setNotice("");
    try {
      if (retry) {
        await resendClaim(incident.id, incident.version);
        setNotice("Đã yêu cầu gửi lại. Kiểm tra trạng thái email sau khi tải lại.");
      } else {
        await recordClaimPayment(incident.id, { version: incident.version, next: form.get("next"), amount: incident.requestedAmount, evidence: form.get("evidence") });
        setNotice("Đã ghi nhận xử lý khoản bồi thường.");
      }
      onChange();
    } catch (failure) { setError(getErrorMessage(failure, "Không thể xử lý khoản bồi thường.")); }
    finally { pending.current = false; setBusy(false); }
  }
  if (area !== "staff" && area !== "admin") return null;
  return <div className="space-y-3">
    {error ? <Notice error>{error}</Notice> : null}
    {notice ? <Notice>{notice}</Notice> : null}
    {incident.claim?.dueDate ? <p>{incident.claim.emailSentAt ? `Email bồi thường đã gửi: ${dateTime(incident.claim.emailSentAt)}` : "Email bồi thường chưa gửi thành công"}</p> : null}
    {unsettled && incident.status === "CLAIMED" && incident.claim?.dueDate && !incident.claim.emailSentAt ? <button className="btn-secondary" disabled={busy} onClick={event => submit(event, true)}>Gửi lại yêu cầu bồi thường</button> : null}
    {unsettled ? <form className="grid gap-3" onSubmit={submit} aria-label="Xử lý bồi thường">
      <Field label="Ghi nhận bồi thường"><select name="next"><option value="CUSTOMER_PAID">Khách đã trả đủ {money(incident.requestedAmount)}</option>{area === "admin" ? <option value="WAIVED">Miễn khoản bồi thường</option> : null}</select></Field>
      <Field label="Căn cứ thanh toán / lý do miễn"><input name="evidence" required maxLength={1500} /></Field>
      <button className="btn-secondary" disabled={busy}>Lưu xử lý bồi thường</button>
    </form> : null}
  </div>;
}

export function MyCompensationClaims() {
  const request = useApiData("/incidents/my-claims");
  return <section className="panel mb-5 space-y-3" aria-label="Yêu cầu bồi thường của tôi">
    <h2 className="text-lg font-semibold">Yêu cầu bồi thường</h2>
    {request.loading ? <p role="status">Đang tải yêu cầu bồi thường...</p> : request.error ? <Notice error>{request.error}<button className="btn-secondary" onClick={request.reload}>Thử tải lại bồi thường</button></Notice> : <>
      {request.data?.debt?.count > 0 ? <Notice error>Tài khoản có công nợ: {request.data.debt.count} khoản quá hạn, tổng {money(request.data.debt.total)}. Cần trả hoặc được miễn trước khi đặt đơn mới.</Notice> : null}
      {request.data?.claims?.length ? request.data.claims.map(({ incident, vehicleName, vehicleId }) => <article key={incident.id} className="rounded-xl border p-4">
        <p>{vehicleName || vehicleId} · <Link to={`/user/bookings/${encodeURIComponent(incident.bookingId)}`}>Đơn {incident.bookingId}</Link></p>
        <p>{incidentStatusLabels[incident.status] || "Chưa xác định"}</p>
        <ClaimDetails incident={incident} />
      </article>) : <p>Chưa có yêu cầu bồi thường.</p>}
    </>}
  </section>;
}
