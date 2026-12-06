import { useEffect, useState } from "react";
import { Navigate, useNavigate } from "react-router-dom";
import { useAuth } from "../../context/AuthContext";
import { homePathForRole, getErrorMessage } from "../../utils/roles";
import { fetchCurrentUser } from "../../api/auth";
import { COOLDOWN_SECONDS, resendSecondsLeft } from "../../utils/emailCooldown";

export default function VerifyEmailPage() {
  const { user, isAuthenticated, loading, verifyEmail, resendEmail } = useAuth();
  const navigate = useNavigate();
  const [code, setCode] = useState("");
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  // R3: null until the server says when the code was sent; the button stays off meanwhile.
  const [remaining, setRemaining] = useState(null);

  useEffect(() => {
    if (!isAuthenticated || user?.emailVerified) return undefined;
    let active = true;
    fetchCurrentUser()
      .then(profile => { if (active) setRemaining(resendSecondsLeft(profile?.emailCodeSentAt)); })
      .catch(() => { if (active) setRemaining(0); });
    return () => { active = false; };
  }, [isAuthenticated, user?.emailVerified]);

  useEffect(() => {
    if (remaining === null || remaining <= 0) return undefined;
    const timer = window.setInterval(() => setRemaining(value => Math.max(0, value - 1)), 1000);
    return () => window.clearInterval(timer);
  }, [remaining]);
  if (!loading && !isAuthenticated) return <Navigate to="/login" replace />;
  if (user?.role && user.role !== "USER") return <Navigate to={homePathForRole(user.role)} replace />;
  if (user?.emailVerified) return <Navigate to="/user/bookings" replace />;

  const verify = async event => {
    event.preventDefault(); setError(""); setMessage(""); setBusy(true);
    try { await verifyEmail(code); navigate("/user/bookings", { replace: true }); }
    catch (err) { setError(getErrorMessage(err, "Không thể xác thực mã.")); }
    finally { setBusy(false); }
  };
  const resend = async () => {
    setError(""); setMessage(""); setBusy(true);
    try { await resendEmail(); setRemaining(COOLDOWN_SECONDS); setMessage("Đã gửi mã mới. Mã cũ không còn hiệu lực."); }
    catch (err) { setError(getErrorMessage(err, "Không thể gửi lại mã.")); }
    finally { setBusy(false); }
  };
  return <div className="mx-auto max-w-md px-4 py-16">
    <h1 className="text-2xl font-bold text-slate-900">Xác thực email</h1>
    <p className="mt-2 text-sm text-slate-600">Nhập mã 6 chữ số đã gửi tới {user?.email}. Chế độ dev-log chỉ dùng để thử nghiệm.</p>
    <form onSubmit={verify} className="mt-8 space-y-4 rounded-2xl border border-slate-200 bg-white p-6 shadow-sm">
      {error ? <p role="alert" className="rounded-lg bg-rose-50 px-3 py-2 text-sm text-rose-700">{error}</p> : null}
      {message ? <p role="status" className="rounded-lg bg-teal-50 px-3 py-2 text-sm text-teal-800">{message}</p> : null}
      <label className="block text-sm font-medium text-slate-700">Mã xác thực
        <input required inputMode="numeric" pattern="[0-9]{6}" maxLength={6} value={code} onChange={event => setCode(event.target.value.replace(/\D/g, ""))} className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-lg tracking-[0.4em]" />
      </label>
      <button className="btn w-full" disabled={busy || code.length !== 6}>{busy ? "Đang xác thực..." : "Xác thực email"}</button>
      <button type="button" className="btn-secondary w-full" disabled={busy || remaining === null || remaining > 0} onClick={resend}>{remaining > 0 ? `Gửi lại sau ${remaining}s` : "Gửi lại mã"}</button>
    </form>
  </div>;
}
