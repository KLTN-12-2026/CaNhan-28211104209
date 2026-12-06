import apiClient from './client';

export const MAX_TRIP_STOPS = 6;
const STATUSES = ['VERIFIED', 'NO_ROUTE', 'UNAVAILABLE'];
const finite = (value) => Number.isFinite(value) && value >= 0;
const point = (p) => p && Number.isFinite(p.latitude) && Number.isFinite(p.longitude) && Math.abs(p.latitude) <= 90 && Math.abs(p.longitude) <= 180;

const AVAILABILITY = ['OPEN', 'OPENS_LATER', 'CLOSED', 'UNKNOWN'];
const HH_MM = /^(?:[01]\d|2[0-3]):[0-5]\d$/;
const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;
const moment = (m) => m == null || (ISO_DATE.test(m.date || '') && HH_MM.test(m.time || ''));
const arrival = (a) => a == null || (moment(a) && AVAILABILITY.includes(a.availability) && (a.availability === 'OPENS_LATER' ? HH_MM.test(a.opensAt || '') : a.opensAt == null));

/**
 * Request body for one suggestion: either an own booking (its pickup date) or two branches and a date, never both;
 * plus an optional departure time (HH:mm) the customer gives — a booking keeps a date, not a clock time.
 */
export function tripRouteBody({ bookingId, pickupBranchId, returnBranchId, date, departureTime = '', stopIds = [] }) {
  if (stopIds.length > MAX_TRIP_STOPS) throw new Error(`Chọn tối đa ${MAX_TRIP_STOPS} điểm ghé.`);
  if (new Set(stopIds).size !== stopIds.length) throw new Error('Mỗi điểm ghé chỉ chọn một lần.');
  if (departureTime && !HH_MM.test(departureTime)) throw new Error('Giờ khởi hành phải có dạng HH:mm.');
  const time = departureTime ? { departureTime } : {};
  if (bookingId) return { bookingId, ...time, stopIds };
  if (!pickupBranchId || !returnBranchId || !ISO_DATE.test(date || '')) throw new Error('Chọn chi nhánh nhận, chi nhánh trả và ngày đi.');
  return { pickupBranchId, returnBranchId, date, ...time, stopIds };
}

/** Rejects a response that would let the page show an unverified distance, line or link. */
export function validateTripPlan(data) {
  if (!data || !['ONE_WAY', 'LOOP'].includes(data.mode) || !STATUSES.includes(data.status) || typeof data.attribution !== 'string'
    || !point(data.pickup) || !point(data.destination) || !Array.isArray(data.candidates) || !Array.isArray(data.path) || !Array.isArray(data.stopIds))
    throw new Error('Phản hồi gợi ý lộ trình không hợp lệ.');
  if (data.status === 'VERIFIED') {
    if (!finite(data.distanceMeters) || !finite(data.durationSeconds)) throw new Error('Ước tính lộ trình không hợp lệ.');
    if (!data.path.every(point)) throw new Error('Đường đi trả về không hợp lệ.');
    if (data.googleMapsUrl != null && !String(data.googleMapsUrl).startsWith('https://www.google.com/maps/dir/?api=1&')) throw new Error('Liên kết bản đồ không hợp lệ.');
    for (const c of data.candidates) {
      if (!c?.locationId || !point(c) || !STATUSES.includes(c.detourStatus)) throw new Error('Điểm ghé trả về không hợp lệ.');
      if (c.detourStatus === 'VERIFIED' ? !finite(c.detourMeters) || !finite(c.detourSeconds) : c.detourMeters != null || c.detourSeconds != null)
        throw new Error('Quãng đi vòng chưa kiểm chứng không được có số liệu.');
      if (!arrival(c.arrival) || (c.detourStatus !== 'VERIFIED' && c.arrival != null)) throw new Error('Giờ đến dự kiến không hợp lệ.');
    }
    const schedule = data.schedule ?? [];
    if (!Array.isArray(schedule) || !moment(data.departure) || !moment(data.destinationArrival)
      || !schedule.every((s) => s?.locationId && data.stopIds.includes(s.locationId) && arrival(s.arrival) && moment(s.leave)))
      throw new Error('Lịch dự kiến trả về không hợp lệ.');
  } else if (data.distanceMeters != null || data.durationSeconds != null || data.path.length || data.candidates.length || data.googleMapsUrl != null) {
    throw new Error('Tuyến chưa kiểm chứng không được có số liệu ước tính.');
  }
  return data;
}

export async function suggestTripRoute(input, signal) {
  const { data } = await apiClient.post('/ai/trip-routes/suggest', tripRouteBody(input), { signal });
  return validateTripPlan(data);
}

/** Admin: current coordinates of every branch (null until entered). */
export async function listBranchCoordinates() {
  const { data } = await apiClient.get('/admin/branch-coordinates');
  return Array.isArray(data) ? data : [];
}

/** Admin: both coordinates or neither, up to 7 decimals; the row version guards concurrent edits. */
export function coordinatesBody(latitudeText, longitudeText, expectedVersion) {
  const lat = String(latitudeText ?? '').trim(), lon = String(longitudeText ?? '').trim();
  if (!lat && !lon) return { latitude: null, longitude: null, expectedVersion };
  if (!lat || !lon) throw new Error('Nhập cả vĩ độ và kinh độ, hoặc để trống cả hai.');
  const pattern = /^-?\d{1,3}(\.\d{1,7})?$/;
  if (!pattern.test(lat) || !pattern.test(lon)) throw new Error('Tọa độ là số thập phân, tối đa 7 chữ số sau dấu chấm.');
  const latitude = Number(lat), longitude = Number(lon);
  if (Math.abs(latitude) > 90 || Math.abs(longitude) > 180) throw new Error('Vĩ độ trong khoảng -90..90, kinh độ trong khoảng -180..180.');
  return { latitude, longitude, expectedVersion };
}

export async function saveBranchCoordinates(branchId, latitudeText, longitudeText, expectedVersion) {
  const { data } = await apiClient.put(`/admin/branches/${encodeURIComponent(branchId)}/coordinates`, coordinatesBody(latitudeText, longitudeText, expectedVersion));
  return data;
}
