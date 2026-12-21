import { useApiData } from "../../hooks/useApiData";
import { Notice } from "../common/PageKit";

// NV5 (user decision 21/12/2026): planned maintenance confirms the exact affected bookings; an incident or a return
// flagged for maintenance locks the car at once and Staff reads the list afterwards. Nothing is cancelled automatically.
const dayFormat = new Intl.DateTimeFormat("vi-VN", { timeZone: "Asia/Ho_Chi_Minh", day: "2-digit", month: "2-digit", year: "numeric" });
const STATUS = { PENDING: "Đang giữ chỗ", CONFIRMED: "Đã xác nhận" };
const impactPath = (vehicleId) => `/vehicles/${encodeURIComponent(vehicleId)}/maintenance-impact`;
export const describeImpact = (item) =>
  `Đơn ${item.bookingId} · ${STATUS[item.status] || item.status} · ${dayFormat.format(new Date(item.startAt))} – ${dayFormat.format(new Date(item.endAt))}`;

/** Reads the affected list and asks for confirmation when it is not empty. Resolves to the revision, or null when cancelled. */
export async function confirmMaintenance(apiClient, confirm, vehicle) {
  const { data } = await apiClient.get(impactPath(vehicle.id));
  const items = data.bookings || [];
  if (!items.length) return data.revision;
  const lines = items.map(describeImpact).join("; ");
  const accepted = await confirm(`Chuyển xe ${vehicle.name} sang bảo trì sẽ ảnh hưởng ${items.length} đơn: ${lines}. Các đơn này không tự hủy; nhân viên chi nhánh nhận cần liên hệ khách và xử lý. Tiếp tục?`);
  return accepted ? data.revision : null;
}

// Callers remount the panel with a new key each time the car is locked or the list is reopened, so it is read fresh.
export function MaintenanceImpactPanel({ vehicleId, vehicleName, onClose }) {
  const request = useApiData(impactPath(vehicleId));
  const items = request.data?.bookings || [];
  return <section className="panel space-y-3" aria-label="Đơn bị ảnh hưởng do xe bảo trì">
    <div className="flex items-center justify-between gap-2">
      <h2 className="font-semibold">Đơn bị ảnh hưởng · {vehicleName}</h2>
      <div className="flex gap-2">
        <button type="button" className="btn-secondary" disabled={request.loading} onClick={request.reload}>Tải lại</button>
        {onClose ? <button type="button" className="btn-secondary" onClick={onClose}>Đóng</button> : null}
      </div>
    </div>
    {request.loading ? <p>Đang tải danh sách đơn...</p> : request.error ? <Notice error>{request.error}</Notice> : items.length ? <>
      <p className="text-sm text-slate-600">
        Xe đang bảo trì nên các đơn dưới đây không thể xác nhận hoặc bàn giao. Nhân viên chi nhánh nhận liên hệ khách rồi hủy với nguyên nhân doanh nghiệp, xử lý từ đơn trên cùng (đơn muộn nhất) để không làm đứt tuyến của các đơn sau.
      </p>
      <ul className="space-y-1 text-sm">{items.map((item) => <li key={item.bookingId}>{describeImpact(item)}</li>)}</ul>
    </> : <p className="text-sm text-slate-600">Không có đơn nào cần xử lý.</p>}
  </section>;
}
