import { useRef, useState } from "react";
import apiClient from "../../api/client";
import { Field, Notice, dateTime, money } from "../common/PageKit";
import { getErrorMessage } from "../../utils/roles";

/**
 * NV5c: when a confirmed booking's car is in maintenance, Staff of the pickup branch proposes another car and the customer
 * accepts or declines on the booking page. The price never changes; the contract is reissued and accepted again.
 */
const STATUS = {
  PROPOSED: "Đang chờ khách trả lời",
  ACCEPTED: "Khách đã đồng ý đổi xe",
  DECLINED: "Khách không đồng ý đổi xe",
  EXPIRED: "Đề xuất đã hết hạn",
};
const path = (bookingId) => `/bookings/${encodeURIComponent(bookingId)}/vehicle-swap`;

export function describeSwap(swap) {
  if (!swap) return null;
  return `${swap.originalVehicleName} (${swap.originalPlate}) → ${swap.replacementVehicleName} (${swap.replacementPlate})`;
}

function ProposalFacts({ swap }) {
  return (
    <dl className="grid gap-2 text-sm sm:grid-cols-2">
      <div><dt className="text-slate-500">Xe đã đặt</dt><dd>{swap.originalVehicleName} · {swap.originalPlate}</dd></div>
      <div><dt className="text-slate-500">Xe thay thế</dt><dd>{swap.replacementVehicleName} · {swap.replacementPlate} · {swap.replacementSeats} chỗ · {swap.replacementTransmission === "AUTO" ? "số tự động" : "số sàn"}</dd></div>
      <div><dt className="text-slate-500">Giá thuê theo đơn</dt><dd>{money(swap.dailyPrice)}/ngày · tổng {money(swap.total)}</dd></div>
      <div><dt className="text-slate-500">Giá niêm yết xe thay thế</dt><dd>{money(swap.replacementListDailyPrice)}/ngày</dd></div>
      <div className="sm:col-span-2"><dt className="text-slate-500">Lý do</dt><dd>{swap.reason}</dd></div>
      <div className="sm:col-span-2"><dt className="text-slate-500">Trả lời trước</dt><dd>{dateTime(swap.expiresAt)}</dd></div>
    </dl>
  );
}

function CustomerAnswer({ booking, swap, onSaved }) {
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  async function answer(verb) {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(verb);
    setError("");
    try {
      await apiClient.post(`${path(booking.id)}/${encodeURIComponent(swap.id)}/${verb}`, { version: booking.version });
      onSaved?.();
    } catch (answerError) {
      setError(getErrorMessage(answerError, "Chưa ghi nhận được câu trả lời. Vui lòng tải lại đơn."));
    } finally {
      inFlight.current = false;
      setBusy("");
    }
  }
  return (
    <section className="panel space-y-3 border-amber-300 bg-amber-50" aria-label="Đề xuất đổi xe">
      <h2 className="text-lg font-semibold">Chi nhánh đề xuất đổi xe</h2>
      <p className="text-sm">Xe bạn đặt đang bảo trì. Bạn có thể nhận xe thay thế với giá thuê, tiền cọc và tổng tiền giữ nguyên. Nếu đồng ý, hợp đồng được phát hành lại và bạn cần bấm Đồng ý hợp đồng mới trước khi nhận xe. Nếu không đồng ý, chi nhánh sẽ liên hệ và hủy đơn do nguyên nhân từ phía cửa hàng.</p>
      <ProposalFacts swap={swap} />
      {error ? <Notice error>{error}</Notice> : null}
      <div className="flex flex-wrap gap-2">
        <button type="button" className="btn" disabled={Boolean(busy)} onClick={() => answer("accept")}>{busy === "accept" ? "Đang ghi nhận..." : "Đồng ý đổi xe"}</button>
        <button type="button" className="btn-secondary" disabled={Boolean(busy)} onClick={() => answer("decline")}>{busy === "decline" ? "Đang ghi nhận..." : "Không đồng ý"}</button>
      </div>
    </section>
  );
}

function StaffProposal({ booking, onSaved }) {
  const [open, setOpen] = useState(false);
  const [state, setState] = useState({ loading: false, error: "", data: null });
  const [choice, setChoice] = useState("");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  async function load() {
    setOpen(true);
    setState({ loading: true, error: "", data: null });
    setChoice("");
    try {
      const response = await apiClient.get(`${path(booking.id)}/candidates`);
      setState({ loading: false, error: "", data: response.data });
    } catch (loadError) {
      setState({ loading: false, error: getErrorMessage(loadError, "Chưa tải được danh sách xe thay thế."), data: null });
    }
  }
  async function submit(event) {
    event.preventDefault();
    if (!choice || !reason.trim() || inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    setError("");
    try {
      await apiClient.post(path(booking.id), { version: booking.version, replacementVehicleId: choice, reason: reason.trim() });
      setOpen(false);
      onSaved?.();
    } catch (proposeError) {
      setError(getErrorMessage(proposeError, "Chưa gửi được đề xuất đổi xe."));
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }
  if (!open) {
    return (
      <button type="button" className="btn-secondary" onClick={load}>
        {booking.vehicleSwap?.status === "PROPOSED" ? "Đề xuất xe khác" : "Tìm xe thay thế"}
      </button>
    );
  }
  const vehicles = state.data?.vehicles || [];
  return (
    <form className="space-y-3" aria-label="Đề xuất xe thay thế" onSubmit={submit}>
      {state.loading ? <p role="status" className="text-sm text-slate-600">Đang tìm xe phù hợp...</p> : null}
      {state.error ? <Notice error>{state.error}</Notice> : null}
      {state.data && !vehicles.length ? <p className="text-sm text-slate-600">Không có xe nào cùng hộp số, đủ số chỗ, còn giấy tờ và trống lịch cho chuyến này. Hãy liên hệ khách và hủy đơn do nguyên nhân kinh doanh.</p> : null}
      {vehicles.length ? (
        <fieldset className="space-y-2">
          <legend className="text-sm font-medium">Chọn xe thay thế (giá đơn giữ nguyên {money(state.data.dailyPrice)}/ngày)</legend>
          {vehicles.map((vehicle) => (
            <label key={vehicle.vehicleId} className="flex gap-2 text-sm">
              <input type="radio" name="replacement" value={vehicle.vehicleId} checked={choice === vehicle.vehicleId} onChange={() => setChoice(vehicle.vehicleId)} />
              {vehicle.name} · {vehicle.plate} · {vehicle.seats} chỗ · niêm yết {money(vehicle.listDailyPrice)}/ngày
            </label>
          ))}
        </fieldset>
      ) : null}
      {vehicles.length ? (
        <Field label="Lý do đổi xe (khách sẽ thấy)">
          <textarea className="input" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
        </Field>
      ) : null}
      {error ? <Notice error>{error}</Notice> : null}
      <div className="flex flex-wrap gap-2">
        {vehicles.length ? <button className="btn" disabled={!choice || !reason.trim() || busy}>{busy ? "Đang gửi..." : "Gửi đề xuất cho khách"}</button> : null}
        <button type="button" className="btn-secondary" onClick={() => setOpen(false)}>Đóng</button>
      </div>
    </form>
  );
}

export default function VehicleSwap({ booking, role, assignedPickup, onSaved }) {
  const swap = booking?.vehicleSwap;
  const confirmed = booking?.status === "CONFIRMED";
  if (role === "USER") {
    if (swap?.status === "PROPOSED" && confirmed) return <CustomerAnswer booking={booking} swap={swap} onSaved={onSaved} />;
    if (!swap || swap.status === "PROPOSED") return null;
    return <p className="panel text-sm text-slate-700" data-testid="vehicle-swap-status">Đổi xe: {describeSwap(swap)} — {STATUS[swap.status] || swap.status}.</p>;
  }
  const canPropose = role === "STAFF" && assignedPickup && confirmed;
  if (!swap && !canPropose) return null;
  return (
    <section className="panel space-y-3" aria-label="Đổi xe do bảo trì">
      <h2 className="text-lg font-semibold">Đổi xe do bảo trì</h2>
      {swap ? <p className="text-sm">{describeSwap(swap)} — <strong>{STATUS[swap.status] || swap.status}</strong>{swap.status === "PROPOSED" ? ` (hạn ${dateTime(swap.expiresAt)})` : ""}.</p> : (
        <p className="text-sm text-slate-600">Khi xe của đơn đang bảo trì, đề xuất một xe khác cùng hộp số, đủ số chỗ; giá đơn giữ nguyên và khách phải đồng ý.</p>
      )}
      {swap?.status === "DECLINED" || swap?.status === "EXPIRED" ? <p className="text-sm text-slate-600">Liên hệ khách; nếu không có phương án khác, hủy đơn do nguyên nhân kinh doanh.</p> : null}
      {canPropose ? <StaffProposal key={`${booking.id}-${booking.version}`} booking={booking} onSaved={onSaved} /> : null}
    </section>
  );
}
