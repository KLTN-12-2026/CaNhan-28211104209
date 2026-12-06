// F-02 (P4-M4.5): the invoice shows the total and the issue date the backend stored. Display only — the total is
// never recomputed here from the items, so a missing or unreadable total stays hidden rather than guessed.
export function invoiceSummary(doc) {
  if (!doc || typeof doc !== "object") return { issuedAt: null, total: null };
  const issuedAt = doc.issuedAt ?? doc.issued_at ?? null;
  const raw = doc.total;
  const total =
    typeof raw === "number" ? raw : typeof raw === "string" && /^\d+$/.test(raw) ? Number(raw) : null;
  return {
    issuedAt: issuedAt === "" ? null : issuedAt,
    total: Number.isSafeInteger(total) ? total : null,
  };
}
