# Chat Gemini thử nghiệm

Chat mặc định tiếp tục dùng Qwen. Đặt biến môi trường backend `AI_CHAT_PROVIDER=gemini` để chuyển cả lượt soạn trả lời (`ask`) và lượt kiểm tra kiến thức (`confirms`) sang Gemini. Không có retry hoặc fallback sang Qwen, kể cả khi hết hạn mức, timeout, bị chặn hoặc JSON không hợp lệ. Parser tiêu chí và itinerary vẫn giữ cấu hình riêng; `GEMINI_PARSER_ENABLED` không bật chat Gemini.

| Biến backend | Mặc định | Ý nghĩa |
|---|---|---|
| `AI_CHAT_PROVIDER` | `qwen` | Chỉ nhận `qwen` hoặc `gemini`; giá trị khác làm khởi động thất bại |
| `GEMINI_CHAT_MODEL` | `gemini-3.5-flash-lite` | Tên model khớp `gemini-[a-z0-9.-]{1,80}` |
| `GEMINI_API_KEY` | rỗng | Bắt buộc khi chọn Gemini; thiếu key làm khởi động thất bại với “Chưa cấu hình khóa Gemini.” |
| `GEMINI_DAILY_LIMIT` | `200` | Số request thử nghiệm tối đa mỗi ngày, phải lớn hơn 0 |

Đây là cấu hình thử nghiệm, không khẳng định model khả dụng hoặc hạn mức thực tế của tài khoản Google. Kiểm tra riêng trước khi chạy thật. Báo cáo hệ thống vẫn mô tả Qwen. Không đưa key vào frontend, URL, log hoặc phản hồi lỗi. Production cố định HTTPS host `generativelanguage.googleapis.com`, gửi key qua header `x-goog-api-key`; không theo redirect.

Bộ đếm dùng chung cho bean chat trong một tiến trình, lưu trong RAM và đổi ngày tại 00:00 `America/Los_Angeles` (có DST). Cả ask và confirms, kể cả request lỗi đã gửi, đều tính lượt. Không gửi request tiếp theo khi hết giới hạn. Khởi động lại làm mất bộ đếm; nhiều tiến trình có bộ đếm riêng, nên đây không phải hạn mức bền vững cho triển khai nhiều instance. Quota khách hàng 6 lượt/ngày vẫn reserve/commit như cũ: lỗi ask không tiêu lượt khách; confirms lỗi trả false, được xử lý như câu trả lời chưa được xác nhận.

Các lỗi gửi về chat:

- Hết bộ đếm: HTTP 429, “Gemini đã dùng hết N lượt thử nghiệm hôm nay; dừng thử, không chuyển sang Qwen.”
- Google HTTP 429: HTTP 429, “Gemini báo hết hạn mức (HTTP 429); dừng thử, không chuyển sang Qwen.”
- Chặn phản hồi: HTTP 503, lý do được ánh xạ từ `promptFeedback.blockReason` hoặc `finishReason`, như SAFETY, RECITATION, BLOCKLIST, PROHIBITED_CONTENT, SPII, OTHER. Mã lạ dùng thông báo chung, không phản chiếu nội dung API.
- MAX_TOKENS: HTTP 503, “Gemini dừng vì vượt giới hạn độ dài câu trả lời.”
- JSON, schema hoặc envelope sai/quá lớn: HTTP 503, “Gemini trả phản hồi không đúng định dạng.”
- HTTP 400/401/403: HTTP 503, nêu mã HTTP và yêu cầu kiểm tra khóa/quyền API.
- Lỗi máy chủ/timeout/hết deadline: HTTP 503, “Gemini không phản hồi kịp hoặc lỗi máy chủ (…)”.
- Đang có request Gemini khác: HTTP 429; không chiếm permit Qwen/OSRM.

Gemini nhận systemInstruction và lịch sử user/model, schema OpenAPI subset một object gồm reply/intent/citations/criteria nullable. Backend kiểm envelope chỉ có một candidate, một text part (chỉ được kèm chuỗi `thoughtSignature` của Gemini 3.x; functionCall hoặc khóa lạ bị từ chối), kết thúc STOP; giới hạn body 32 KiB, thời gian mỗi call tối đa 30 giây và luôn nằm trong deadline chung. Không nhận functionCall. Backend đổi về hai shape chat hiện có, kiểm citations, kiểu dữ liệu và grounding; ngày/tiêu chí không hợp lệ được xử lý theo validator Qwen hiện hành. Hợp đồng `/api/v1/ai/chat` không đổi.

Khi dùng Gemini, message hoặc lịch sử có email/SĐT/chuỗi số giấy tờ bị từ chối trước model; payload confirms có các dữ liệu này trả false và không gửi. Đây là phát hiện mẫu, không bảo đảm nhận ra tên người hoặc mọi dữ liệu cá nhân. Nội dung còn lại được gửi cho nhà cung cấp bên ngoài. Diagnostics chỉ ghi provider/model label/cause/thời gian/bộ đếm, không ghi nội dung hoặc key.

Kiểm tra offline bằng Java 21 từ `backend/`: `./mvnw -o -B -ntp -Dmaven.repo.local=../.runtime/m2 -Dtest=GeminiChatModelTest,GeminiChatHttpTest,ChatServiceTest,ArchitectureModuleBoundaryTest test`. Các test Gemini dùng HTTP loopback giả và H2 riêng, không gọi Google; không thay thế kiểm tra chất lượng model thật.
