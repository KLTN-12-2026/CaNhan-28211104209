import { vietnamDay } from './bookingQueue.js';
import { planTabLink } from './assistantChat.js';

/** Bookings whose trip is still ahead or under way: only these offer a route suggestion. */
export const TRIP_PLAN_STATUSES = ['PENDING', 'CONFIRMED', 'IN_PROGRESS'];
/** The planner plans at most this many days ahead (ApiItineraryPlannerPage getVietnamDateStrings). */
export const TRIP_PLAN_WINDOW_DAYS = 90;
const DAY_MS = 86400000;

/**
 * NV4: the day and branch the suggestion is for. The plan covers one day of the rental in Vietnam time: the pickup day,
 * or today once that day has passed; it starts from the pickup branch. `opensOn` is set instead of `href` when the
 * pickup day is beyond the planner's window, so the page never silently plans a day outside the trip.
 * Null for a booking that is over, cancelled or has no dates.
 */
export function tripPlan(booking, now = new Date()) {
  if (!booking || !TRIP_PLAN_STATUSES.includes(booking.status)) return null;
  const pickup = vietnamDay(booking.startAt), dropoff = vietnamDay(booking.endAt), today = vietnamDay(now);
  if (!pickup || !dropoff || !today || dropoff < today) return null;
  const day = pickup >= today ? pickup : today;
  if (day > vietnamDay(now.getTime() + TRIP_PLAN_WINDOW_DAYS * DAY_MS)) {
    return { href: null, day, opensOn: vietnamDay(Date.parse(`${day}T12:00:00+07:00`) - TRIP_PLAN_WINDOW_DAYS * DAY_MS) };
  }
  return { href: planTabLink({ tripDate: day, startBranchId: booking.pickupBranchId || null }), day, opensOn: null };
}

/** The link alone, or null when there is none to open today. */
export function tripPlanLink(booking, now = new Date()) {
  return tripPlan(booking, now)?.href || null;
}
