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

const KNOWLEDGE_ID = /^K-[A-H]\d{2}$/;
export const CHAT_MAX_OPTIONS = 3;

/**
 * L2: suggested approved entries a reply may carry. Required for CLARIFY; allowed only with CLARIFY or an
 * ANSWER without sources (the "no information" reply). Each is a knowledge ID and its title.
 */
export function validChatOptions(intent, options) {
  if (!Array.isArray(options) || options.length > CHAT_MAX_OPTIONS) return false;
  if (options.some(o => !o || typeof o.id !== 'string' || !KNOWLEDGE_ID.test(o.id) || typeof o.title !== 'string'
    || !o.title.trim() || o.title.length > CHAT_MAX_MESSAGE)) return false;
  if (new Set(options.map(o => o.id)).size !== options.length) return false;
  if (intent === 'CLARIFY') return options.length > 0;
  return options.length === 0 || intent === 'ANSWER';
}

/**
 * L4: the other questions of a message with several, offered as buttons under the answer to the first. Any intent
 * may carry them; at most three, each a knowledge ID with a title, no duplicates, and none repeating an entry the
 * reply already cites or suggests.
 */
export function validChatFollowUps(followUps, citations = [], options = []) {
  if (!Array.isArray(followUps) || followUps.length > CHAT_MAX_OPTIONS) return false;
  if (followUps.some(o => !o || typeof o.id !== 'string' || !KNOWLEDGE_ID.test(o.id) || typeof o.title !== 'string'
    || !o.title.trim() || o.title.length > CHAT_MAX_MESSAGE)) return false;
  const ids = followUps.map(o => o.id);
  if (new Set(ids).size !== ids.length) return false;
  const shown = new Set([...(citations || []), ...(options || [])].map(o => o?.id));
  return ids.every(id => !shown.has(id));
}

/**
 * The criteria to keep after a reply: a reply without criteria keeps the current ones; criteria with every field
 * empty are the backend's "search stopped" signal and drop them (CHAT-ROUTING K4, Q5).
 */
export function nextCriteria(current, returned) {
  if (returned === null || returned === undefined) return current;
  return Object.values(returned).some(v => v !== null && v !== undefined) ? returned : null;
}

/** Request body for one turn; {@code choice} is the ID of a suggestion the customer clicked. */
export function chatRequestBody({ message, history = [], criteria = null, choice = null }) {
  const body = { message };
  if (history.length) body.messages = history;
  if (criteria) body.criteria = criteria;
  if (choice) body.choice = choice;
  return body;
}
