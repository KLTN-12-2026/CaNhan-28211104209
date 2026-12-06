// EV1 R3: the resend wait follows when the server last sent the code, so reopening the page does not restart it.
export const COOLDOWN_SECONDS = 60;

/** Seconds left before another code may be requested; 0 when unknown (the server still enforces its own wait). */
export function resendSecondsLeft(sentAt, now = Date.now(), cooldown = COOLDOWN_SECONDS) {
  const sent = sentAt ? Date.parse(sentAt) : NaN;
  if (!Number.isFinite(sent)) return 0;
  const left = Math.ceil((sent + cooldown * 1000 - now) / 1000);
  return Math.min(cooldown, Math.max(0, left));
}
