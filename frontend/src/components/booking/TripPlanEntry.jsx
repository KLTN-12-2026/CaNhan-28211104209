import { Link } from "react-router-dom";
import { tripPlan } from "../../utils/tripPlanLink";

const shortDay = (day) => day.split("-").reverse().join("/");

/** NV4: the customer's way into the one-day sightseeing planner, from the booking, with the trip's day and pickup branch. */
export default function TripPlanEntry({ booking, now = new Date() }) {
  const plan = tripPlan(booking, now);
  if (!plan) return null;
  return (
    <section aria-label="Gợi ý lộ trình cho chuyến thuê" className="rounded-xl border border-teal-100 bg-teal-50/60 p-4">
      <p className="text-sm text-slate-700">
        Gợi ý các điểm tham quan trong một ngày của chuyến thuê ({shortDay(plan.day)}), xuất phát từ chi nhánh nhận xe.
      </p>
      {plan.href ? (
        <Link className="btn-secondary mt-3 inline-flex" to={plan.href}>Gợi ý lộ trình cho chuyến thuê</Link>
      ) : (
        <p className="mt-2 text-sm text-slate-600" role="note">
          Gợi ý chỉ lập cho 90 ngày tới; bạn mở được từ ngày {shortDay(plan.opensOn)}.
        </p>
      )}
    </section>
  );
}
