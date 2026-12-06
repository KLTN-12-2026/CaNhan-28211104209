import { useRef, useState } from 'react';
import { proposeOtherPenalty, decideOtherPenalty } from '../../api/rental';
import { getErrorMessage } from '../../utils/roles';
import { Field, Notice, money } from '../common/PageKit';

const statuses = { PENDING_APPROVAL: 'Chờ Admin duyệt', APPROVED: 'Đã duyệt', REJECTED: 'Đã từ chối' };
export default function OtherPenalties({ booking, role, assignedReturn, onSaved }) {
  const [amount, setAmount] = useState('');
  const [reason, setReason] = useState('');
  const [decisionReason, setDecisionReason] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [sent, setSent] = useState(false);
  const guard = useRef(false);
  const penalties = booking.returnAssessment?.otherPenalties || [];
  const returned = booking.status === 'RETURNED';
  const canPropose = returned && role === 'STAFF' && assignedReturn;
  const canDecide = returned && role === 'ADMIN';
  if (!canPropose && penalties.length === 0) return null;
  async function send(action) {
    if (guard.current || sent) return;
    guard.current = true; setBusy(true); setError('');
    try { await action(); setSent(true); await onSaved(); }
    catch (e) {
      setError(getErrorMessage(e, 'Chưa xác minh được kết quả. Tải lại đơn trước khi thao tác tiếp.'));
      if (!e.response || e.response.status >= 500 || e.response.status === 409) setSent(true);
    } finally { guard.current = false; setBusy(false); }
  }
  return <section className="panel space-y-3" aria-label="Phạt khác">
    <h2 className="text-lg font-semibold">Phạt khác</h2>
    <p>Khoản đề nghị chỉ thành khoản phải thu sau khi Admin duyệt. Còn chờ duyệt thì chưa thể hoàn tất đơn. Không tự trừ cọc.</p>
    <ul className="space-y-3">{penalties.map(p => <li key={p.id} className="border-t pt-3">
      <strong>{money(p.amountVnd)} — {statuses[p.status]}</strong><p>{p.reason}</p>
      {p.decisionReason && <p>Lý do quyết định: {p.decisionReason}</p>}
      {canDecide && p.status === 'PENDING_APPROVAL' && <div className="flex gap-3">
        <button type="button" className="btn" disabled={busy || sent} onClick={() => send(() => decideOtherPenalty(booking.id, p.id, { status: 'APPROVED', expectedVersion: booking.version }))}>Duyệt khoản phạt</button>
        <button type="button" className="btn-secondary" disabled={busy || sent || !decisionReason.trim()} onClick={() => send(() => decideOtherPenalty(booking.id, p.id, { status: 'REJECTED', reason: decisionReason.trim(), expectedVersion: booking.version }))}>Từ chối khoản phạt</button>
      </div>}
    </li>)}</ul>
    {canDecide && penalties.some(p => p.status === 'PENDING_APPROVAL') && <Field label="Lý do từ chối khoản phạt"><textarea maxLength={2000} disabled={busy || sent} value={decisionReason} onChange={e => setDecisionReason(e.target.value)} /></Field>}
    {canPropose && <form className="space-y-3" aria-label="Đề nghị phạt khác" onSubmit={e => {
      e.preventDefault();
      if (!Number.isSafeInteger(Number(amount)) || Number(amount) <= 0 || !reason.trim()) { setError('Nhập số tiền VND nguyên dương và lý do.'); return; }
      send(() => proposeOtherPenalty(booking.id, { amountVnd: Number(amount), reason: reason.trim(), expectedVersion: booking.version }));
    }}>
      <fieldset disabled={busy || sent} className="space-y-3">
        <Field label="Số tiền phạt khác (VND)"><input required type="number" min="1" step="1" value={amount} onChange={e => setAmount(e.target.value)} /></Field>
        <Field label="Lý do đề nghị phạt"><textarea required maxLength={2000} value={reason} onChange={e => setReason(e.target.value)} /></Field>
        <button className="btn-secondary">Gửi Admin duyệt</button>
      </fieldset>
    </form>}
    {error && <Notice error>{error}</Notice>}
    {sent && <><Notice>Đã gửi thao tác. Đọc lại đơn để kiểm tra kết quả trước khi tiếp tục.</Notice><button type="button" className="btn-secondary" disabled={busy} onClick={onSaved}>Tải lại kết quả khoản phạt</button></>}
  </section>;
}
