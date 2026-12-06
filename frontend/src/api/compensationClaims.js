import apiClient from "./client";
export const recordClaimPayment = (id, payload) => apiClient.post(`/incidents/${encodeURIComponent(id)}/claim-payment`, payload);
export const resendClaim = (id, version) => apiClient.post(`/incidents/${encodeURIComponent(id)}/resend-claim`, { version });
