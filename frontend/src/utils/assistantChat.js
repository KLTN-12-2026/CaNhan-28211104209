/** Suggested first questions; each is answered from the approved knowledge or starts a vehicle search. */
export const CHAT_SUGGESTIONS = [
  'Thuê xe cần giấy tờ gì?',
  'Có phải đặt cọc không?',
  'Tìm giúp mình xe cho 4 người',
];

/** The customer's question: 1-500 characters (the backend refuses longer ones with 400). */
export const CHAT_MAX_MESSAGE = 500;
/** One earlier assistant turn: an approved entry can be longer than a question. */
export const CHAT_MAX_ASSISTANT_TURN = 1000;
export const CHAT_MAX_HISTORY = 20;

export const CHAT_CUT_NOTICE = `Câu hỏi tối đa ${CHAT_MAX_MESSAGE} ký tự; phần dư đã bị cắt. Bạn nên tách thành từng câu hỏi ngắn.`;

/**
 * Keeps typed or pasted text within {@link CHAT_MAX_MESSAGE}. Returns the text to show and whether anything was cut,
 * so the input can say so instead of dropping text silently. A cut never splits an emoji or other surrogate pair.
 */
export function limitChatInput(value) {
  const text = typeof value === 'string' ? value : '';
  if (text.length <= CHAT_MAX_MESSAGE) return { text, cut: false };
  let end = CHAT_MAX_MESSAGE;
  const last = text.charCodeAt(end - 1);
  if (last >= 0xd800 && last <= 0xdbff) end--;
  return { text: text.slice(0, end), cut: true };
}

function turnLimit(role) { return role === 'user' ? CHAT_MAX_MESSAGE : CHAT_MAX_ASSISTANT_TURN; }

/** Earlier turns for the API: newest last, at most 20, user/assistant text only, each within its role's limit. */
export function chatHistory(messages) {
  return messages
    .filter(m => (m.role === 'user' || m.role === 'assistant') && typeof m.text === 'string' && m.text.trim() && m.text.length <= turnLimit(m.role))
    .slice(-CHAT_MAX_HISTORY)
    .map(m => ({ role: m.role, text: m.text }));
}
