import apiClient from "./client";

export async function listActiveLocations(signal) {
  const { data } = await apiClient.get("/ai/locations", { signal });
  return data;
}

/** C-ITIN-AREA: the active places within 30 km (straight line) of one branch, nearest first. */
export async function listAreaLocations(branchId, signal) {
  const { data } = await apiClient.get(`/ai/locations/near-branch/${encodeURIComponent(branchId)}`, { signal });
  return data;
}

export async function previewItinerary(payload, signal) {
  const { data } = await apiClient.post("/ai/itineraries/preview", payload, { signal, timeout: 65000 });
  return data;
}

// P2-M2.3 (G7.4): the server may spend its 60 s budget re-verifying every leg, so the default 20 s timeout would
// report a lost response for a save that still succeeds. Never retried here: a lost response may already be saved.
export async function saveItinerary(payload, signal) {
  const { data } = await apiClient.post("/itineraries", payload, { signal, timeout: 65000 });
  return data;
}

export async function listSavedItineraries(signal) {
  const { data } = await apiClient.get("/itineraries", { signal });
  return data;
}

export async function getSavedItinerary(id, signal) {
  const { data } = await apiClient.get(`/itineraries/${encodeURIComponent(id)}`, { signal });
  return data;
}
