import apiClient from "./client";
export const recordFinePayment = (id, payload) => apiClient.post(`/incidents/${encodeURIComponent(id)}/fine-payment`, payload);
export const resendViolationNotice = (id, version) => apiClient.post(`/incidents/${encodeURIComponent(id)}/resend-notice`, { version });
