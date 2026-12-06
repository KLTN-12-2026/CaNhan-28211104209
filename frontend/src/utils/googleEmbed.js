/**
 * RT-TRIPMAP: Google map embedded in the trip route suggestion (Maps Embed API, directions mode).
 * The key is a browser key restricted by HTTP referrer and to the Maps Embed API only; it is not a server secret.
 * Without a key no iframe is shown. Google draws its own route, so distances and stops still come from OSRM.
 */
export const EMBED_BASE = 'https://www.google.com/maps/embed/v1/';
/** Google Maps URLs opened in a mobile browser accept at most three waypoints (Maps URLs quick reference). */
export const MOBILE_LINK_WAYPOINTS = 3;

export function googleEmbedKey(env = import.meta.env) {
  const key = String(env?.VITE_GOOGLE_MAPS_EMBED_KEY ?? '').trim();
  return /^[A-Za-z0-9_-]{20,100}$/.test(key) ? key : '';
}

const coord = (p) => `${p.latitude.toFixed(7)},${p.longitude.toFixed(7)}`;

/** Chosen stops in the order the backend routed them (plan.stopIds), with their stored coordinates. */
export function chosenStops(plan) {
  const byId = new Map((plan?.candidates || []).map((c) => [c.locationId, c]));
  return (plan?.stopIds || []).map((id) => byId.get(id)).filter(Boolean);
}

/** Embed URL for a verified plan, or null (no key, no verified route). */
export function googleEmbedUrl(plan, key) {
  if (!key || !plan || plan.status !== 'VERIFIED') return null;
  const stops = chosenStops(plan);
  if (plan.mode === 'LOOP' && stops.length === 0) {
    return `${EMBED_BASE}view?${new URLSearchParams({ key, center: coord(plan.pickup), zoom: '12' })}`;
  }
  const params = new URLSearchParams({ key, origin: coord(plan.pickup), destination: coord(plan.destination), mode: 'driving' });
  if (stops.length) params.set('waypoints', stops.map(coord).join('|'));
  return `${EMBED_BASE}directions?${params}`;
}
