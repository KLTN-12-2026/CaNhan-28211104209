import apiClient from './client';
import { assistantQuota } from '../utils/assistant';
import { chatRequestBody, validChatFollowUps, validChatOptions, validItineraryLink, validRoutePlaces } from '../utils/assistantChat';

const INTENTS = ['ANSWER', 'SEARCH_VEHICLES', 'ASK_MISSING', 'OUT_OF_SCOPE', 'CLARIFY'];
const KNOWLEDGE_ID = /^K-[A-H]\d{2}$/;
const count = value => Number.isSafeInteger(value) && value >= 0;
const FIELDS = ['pickupDate', 'returnDate', 'pickupBranchId', 'returnBranchId', 'passengers', 'budgetVndTotal', 'transmission', 'budgetPeriod'];
/** The vehicle model asked for, named by the backend; carried back like the other criteria, never a missing field. */
const MODEL = /^[\p{L}\p{N} .-]{2,60}$/u;
const REQUIRED = ['pickupDate', 'returnDate', 'pickupBranchId'];
const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;
/** P8 (owner, 12/12/2026): the approved quality tags; the backend sorts cars carrying them first. */
export const QUALITY_TAGS = ['Tiết kiệm nhiên liệu', 'Ghế êm, rộng', 'Cốp rộng'];

/** Search criteria the client will store and send back: known fields only, each null or of the right shape. */
export function validCriteria(c) {
  if (c === null) return true;
  if (typeof c !== 'object' || Array.isArray(c) || Object.keys(c).some(k => !FIELDS.includes(k) && k !== 'askedField' && k !== 'vehicleModel' && k !== 'qualityTags')) return false;
  const nullOr = (v, ok) => v === null || v === undefined || ok(v);
  return nullOr(c.pickupDate, v => typeof v === 'string' && ISO_DATE.test(v))
    && nullOr(c.returnDate, v => typeof v === 'string' && ISO_DATE.test(v))
    && nullOr(c.pickupBranchId, v => typeof v === 'string' && v.length > 0 && v.length <= 36)
    && nullOr(c.returnBranchId, v => typeof v === 'string' && v.length > 0 && v.length <= 36)
    && nullOr(c.passengers, v => Number.isInteger(v) && v >= 1 && v <= 9)
    && nullOr(c.budgetVndTotal, count)
    && nullOr(c.budgetPeriod, v => v === 'TOTAL' || v === 'DAILY')
    && nullOr(c.transmission, v => v === 'AUTO' || v === 'MANUAL')
    && nullOr(c.askedField, v => REQUIRED.includes(v))
    && nullOr(c.vehicleModel, v => typeof v === 'string' && MODEL.test(v))
    // P8: the approved quality tags read so far, carried back like the other criteria.
    && nullOr(c.qualityTags, v => Array.isArray(v) && v.length > 0 && v.every(t => QUALITY_TAGS.includes(t)) && new Set(v).size === v.length);
}

/** One chat turn. The history and search criteria live only in the browser and are sent back each turn. */
export async function sendChat({ message, history = [], criteria = null, choice = null }, signal) {
  const body = chatRequestBody({ message, history, criteria, choice });
  const { data } = await apiClient.post('/ai/chat', body, { signal, timeout: 65000 });
  if (!validChatResponse(data)) throw new Error('Phản hồi của trợ lý không hợp lệ. Hãy thử lại.');
  return data;
}

/** A card must be a coherent backend fact: its total is the rental plus the route fee. */
export function validCard(card) {
  return Boolean(card) && typeof card.vehicleId === 'string' && card.vehicleId.length > 0 && card.vehicleId.length <= 36
    && typeof card.vehicleName === 'string' && card.vehicleName.trim().length > 0
    && Number.isSafeInteger(card.seats) && card.seats > 0 && Number.isSafeInteger(card.rentalDays) && card.rentalDays > 0
    && count(card.rentalTotal) && count(card.oneWayFee) && count(card.total) && card.total === card.rentalTotal + card.oneWayFee
    && Array.isArray(card.reasonCodes) && card.reasonCodes.every(code => typeof code === 'string')
    && (card.reasonCodes.includes('CATALOG_PRICE')
      // A model asked for before any budget is a list price only: no affordable-day estimate (DEMO-W6).
      ? count(card.dailyPrice) && card.dailyPrice > 0 && (card.affordableDays == null || count(card.affordableDays) && card.affordableDays > 0)
        && card.rentalDays === 1 && card.total === card.dailyPrice && card.oneWayFee === 0
      : card.dailyPrice == null && card.affordableDays == null);
}

export function validChatResponse(data) {
  if (!data || typeof data !== 'object') return false;
  if (!INTENTS.includes(data.intent) || typeof data.reply !== 'string' || !data.reply.trim() || data.reply.length > 2000) return false;
  if (!Array.isArray(data.citations) || data.citations.length > 4
    || data.citations.some(c => !c || typeof c.id !== 'string' || !KNOWLEDGE_ID.test(c.id) || typeof c.title !== 'string' || !c.title.trim())) return false;
  if (!Array.isArray(data.missing) || data.missing.some(m => !FIELDS.includes(m))) return false;
  if (!Array.isArray(data.cards) || data.cards.length > 3 || !data.cards.every(validCard)
    || new Set(data.cards.map(card => card.vehicleId)).size !== data.cards.length) return false;
  // DEMO-W6: while the trip is still asked (ASK_MISSING) the backend may add reference cards: catalog prices or the cars
  // free on the pickup day. Any other card belongs to a search result only.
  if (data.cards.length && data.intent !== 'SEARCH_VEHICLES' && !(data.intent === 'ASK_MISSING'
    && data.cards.every(card => card.reasonCodes.includes('CATALOG_PRICE') || card.reasonCodes.includes('DAY_AVAILABLE')))) return false;
  if (!validCriteria(data.criteria)) return false;
  if (!validChatOptions(data.intent, data.options)) return false;
  if (data.options.length && data.citations.length) return false;
  if (!validChatFollowUps(data.followUps, data.citations, data.options)) return false;
  if (!validRoutePlaces(data.routePlaces, data.intent) || (data.routePlaces && data.cards.length)) return false;
  if (!validItineraryLink(data.itinerary, data.intent) || (data.itinerary && data.cards.length)) return false;
  return assistantQuota(data.quota) !== null;
}
