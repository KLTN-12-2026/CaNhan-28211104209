import { useState } from 'react';
import { saveBranchCoordinates } from '../../api/tripRoutes';
import { getErrorMessage } from '../../utils/roles';

const text = (value) => (value == null ? '' : String(value));

/** Admin: enter a branch's real coordinates (both or neither). Trip route suggestions need them. */
export default function BranchCoordinatesEditor({ coordinates, onSaved }) {
  const [latitude, setLatitude] = useState(text(coordinates?.latitude)), [longitude, setLongitude] = useState(text(coordinates?.longitude));
  const [busy, setBusy] = useState(false), [error, setError] = useState(''), [notice, setNotice] = useState('');
  if (!coordinates) return <p className="text-xs text-slate-500">Chưa tải được tọa độ chi nhánh.</p>;
  const located = coordinates.latitude != null && coordinates.longitude != null;
  async function submit(event) {
    event.preventDefault(); setBusy(true); setError(''); setNotice('');
    try {
      await saveBranchCoordinates(coordinates.branchId, latitude, longitude, coordinates.version);
      setNotice('Đã lưu tọa độ.'); onSaved?.();
    } catch (failure) {
      setError(failure?.response?.status === 409 ? 'Chi nhánh vừa được thay đổi ở nơi khác; hãy tải lại trước khi lưu.' : getErrorMessage(failure, failure.message || 'Chưa lưu được tọa độ.'));
    } finally { setBusy(false); }
  }
  return <form className="space-y-2" aria-label={`Tọa độ chi nhánh ${coordinates.name}`} onSubmit={submit}>
    <p className="text-xs text-slate-500">{located ? `Tọa độ: ${coordinates.latitude}, ${coordinates.longitude}` : 'Chưa có tọa độ — chưa dùng được gợi ý lộ trình cho chi nhánh này.'}</p>
    <div className="flex flex-wrap items-end gap-2">
      <label className="text-sm">Vĩ độ<input inputMode="decimal" value={latitude} onChange={(e) => setLatitude(e.target.value)} placeholder="16.0544000" /></label>
      <label className="text-sm">Kinh độ<input inputMode="decimal" value={longitude} onChange={(e) => setLongitude(e.target.value)} placeholder="108.2022000" /></label>
      <button type="submit" className="btn-secondary" disabled={busy}>{busy ? 'Đang lưu…' : 'Lưu tọa độ'}</button>
    </div>
    <p className="text-xs text-slate-500">Nhập tọa độ thật của chi nhánh (tối đa 7 chữ số thập phân). Để trống cả hai để xóa.</p>
    {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
    {notice && <p role="status" className="text-sm text-green-700">{notice}</p>}
  </form>;
}
