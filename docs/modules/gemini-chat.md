# Chat Gemini

Từ G1 (03/12/2026), chat mặc định dùng Gemini (`gemini-3.5-flash-lite`, gói miễn phí của Google AI Studio) cho cả lượt soạn trả lời (`ask`) và lượt kiểm tra kiến thức (`confirms`). Đặt `AI_CHAT_PROVIDER=none` để tắt chat. Qwen chạy cục bộ qua Ollama đã gỡ ngày 05/12/2026 (RM-QWEN); không có fallback. Thử lại chỉ khi Google trả HTTP 503 (model quá tải tạm thời): backend chờ 1 giây rồi gửi lại đúng request đó; nếu vẫn 503 thì chờ thêm 2 giây và gửi lần cuối (một lần từ 04/12/2026, hai lần từ 06/12/2026). Kết nối tới Google có giới hạn 5 giây (trước 06/12 là 2 giây, làm hỏng các câu hỏi đầu tiên sau khi khởi động); kết nối không mở được thì backend chờ 0,5 giây và mở lại một lần, không tính thêm lượt vì chưa có request nào tới Google. Không thử lại khi hết hạn mức, timeout, bị chặn, JSON không hợp lệ hoặc các mã HTTP khác. Đọc nhu cầu thuê xe chọn provider riêng bằng `AI_CRITERIA_PROVIDER` (mặc định cũng là Gemini, xem [gemini-parser.md](gemini-parser.md)) và dùng chung khóa, model và bộ đếm Gemini; itinerary giữ cấu hình riêng.

| Biến backend | Mặc định | Ý nghĩa |
|---|---|---|
| `AI_CHAT_PROVIDER` | `gemini` | Chỉ nhận `gemini` hoặc `none`; giá trị khác (kể cả `qwen` cũ) làm khởi động thất bại |
| `GEMINI_CHAT_MODEL` | `gemini-3.5-flash-lite` | Tên model khớp `gemini-[a-z0-9.-]{1,80}` |
| `GEMINI_API_KEY` | rỗng | Khóa của Google AI Studio. Thiếu khóa: ứng dụng vẫn khởi động, chat trả 503, `/api/v1/health` báo `ai.chat.readiness=NOT_CONFIGURED`. Khóa sai định dạng (có khoảng trắng, quá 512 ký tự) làm khởi động thất bại |
| `GEMINI_DAILY_LIMIT` | `450` | Số request Gemini tối đa mỗi ngày, dùng chung cho mọi phần gọi Gemini; phải lớn hơn 0 |
| `GEMINI_PER_MINUTE_LIMIT` | `12` | Số request Gemini tối đa trong 60 giây gần nhất; phải lớn hơn 0 |

Gói miễn phí của `gemini-3.5-flash-lite` (AI Studio, ghi nhận 03/12/2026) cho 15 request/phút và 500 request/ngày, đổi ngày lúc 00:00 giờ Pacific. Hai giới hạn của KDrive đặt thấp hơn để ứng dụng tự dừng trước khi Google trả 429 và còn lượt cho kiểm thử. Hạn mức thực tế do Google quyết định và có thể thay đổi; xem trang Rate limit của project trên AI Studio. Ở gói miễn phí, Google có thể dùng nội dung gửi lên để cải thiện sản phẩm, nên backend chặn dữ liệu cá nhân như mô tả bên dưới.

`GEMINI_API_KEY` chỉ ở môi trường backend (ví dụ `backend/.env.local`, được `scripts/operations/start-local-full.py` nạp vì `application.yml` khai báo `app.gemini-api-key: ${GEMINI_API_KEY:}`). Không đưa key vào frontend, URL, log hoặc phản hồi lỗi; health chỉ cho biết có khóa hay không. Production cố định HTTPS host `generativelanguage.googleapis.com`, gửi key qua header `x-goog-api-key`; không theo redirect.

Bộ đếm `GeminiDailyLimit` là một bean dùng chung trong tiến trình, lưu trong RAM và đổi ngày tại 00:00 `America/Los_Angeles` (có DST). Cả ask và confirms, kể cả request lỗi đã gửi, đều tính lượt; lần bị từ chối vì giới hạn phút không tính vào lượt ngày. Không gửi request tiếp theo khi hết giới hạn. Khởi động lại làm mất bộ đếm; nhiều tiến trình có bộ đếm riêng, nên đây không phải hạn mức bền vững cho triển khai nhiều instance. Quota khách hàng 10 lượt/ngày (`AI_DAILY_LIMIT`) vẫn reserve/commit như cũ: lỗi ask (kể cả chưa có khóa) không tiêu lượt khách; confirms lỗi trả false, được xử lý như câu trả lời chưa được xác nhận. Từ RT-P1-CONFIRM3, lỗi của bước này được ghi là `UNAVAILABLE:<nguyên nhân>` (ví dụ `QUOTA`, `DAILY_LIMIT`, `PROVIDER_HTTP`, `DISABLED`) thay vì giống một câu "khong" hợp lệ; khách vẫn nhận "chưa có thông tin" và lượt vẫn tính như trước.

Các lỗi gửi về chat:

- Chưa có khóa: HTTP 503, “Trợ lý AI chưa được cấu hình khóa Gemini; bạn vẫn có thể tìm xe ở trang Tìm xe.”
- Hết lượt ngày của KDrive: HTTP 429, “Trợ lý AI đã dùng hết N lượt Gemini hôm nay; bạn vẫn có thể tìm xe ở trang Tìm xe.”
- Quá lượt phút của KDrive: HTTP 429, “Trợ lý AI đang nhận quá nhiều câu hỏi; vui lòng thử lại sau khoảng một phút.”
- Google HTTP 429: HTTP 429, “Gemini báo hết hạn mức (HTTP 429); vui lòng thử lại sau hoặc tìm xe ở trang Tìm xe.”
- Chặn phản hồi: HTTP 503, lý do được ánh xạ từ `promptFeedback.blockReason` hoặc `finishReason`, như SAFETY, RECITATION, BLOCKLIST, PROHIBITED_CONTENT, SPII, OTHER. Mã lạ dùng thông báo chung, không phản chiếu nội dung API.
- MAX_TOKENS: HTTP 503, “Gemini dừng vì vượt giới hạn độ dài câu trả lời.”
- JSON, schema hoặc envelope sai/quá lớn: HTTP 503, “Gemini trả phản hồi không đúng định dạng.”
- HTTP 400/401/403: HTTP 503, nêu mã HTTP và yêu cầu kiểm tra khóa/quyền API.
- Google HTTP 503 sau khi đã thử lại, hoặc khi không thử lại được (lượt thử lại bị giới hạn ngày/phút từ chối, hoặc deadline chung không còn dài hơn thời gian chờ): HTTP 503, “Trợ lý AI (Gemini) đang quá tải tạm thời (503); câu hỏi này chưa bị tính lượt, bạn vui lòng gửi lại sau ít giây.” Mỗi lần thử lại tính vào giới hạn ngày/phút như một request mới; mỗi lần 503 trước lần thử lại được ghi diagnostics `PROVIDER_HTTP`.
- Lỗi máy chủ khác/timeout/hết deadline: HTTP 503, “Gemini không phản hồi kịp hoặc lỗi máy chủ (…)”.
- Đang có request Gemini khác: HTTP 429; không chiếm permit OSRM.

Gemini nhận systemInstruction và lịch sử user/model, schema OpenAPI subset một object gồm reply/intent/citations/criteria nullable. Backend kiểm envelope chỉ có một candidate, một text part (chỉ được kèm chuỗi `thoughtSignature` của Gemini 3.x; functionCall hoặc khóa lạ bị từ chối), kết thúc STOP; giới hạn body 32 KiB, thời gian mỗi call tối đa 30 giây và luôn nằm trong deadline chung. Không nhận functionCall. Backend đổi về hai shape chat hiện có, kiểm citations, kiểu dữ liệu và grounding; ngày/tiêu chí không hợp lệ được xử lý theo validator hiện hành. Hợp đồng `/api/v1/ai/chat` không đổi.

Message hoặc lịch sử có email/SĐT/chuỗi số giấy tờ bị từ chối trước model; payload confirms có các dữ liệu này trả false và không gửi. Đây là phát hiện mẫu, không bảo đảm nhận ra tên người hoặc mọi dữ liệu cá nhân. Nội dung còn lại được gửi cho nhà cung cấp bên ngoài. Diagnostics chỉ ghi provider/model label/cause/thời gian/bộ đếm, không ghi nội dung hoặc key.

Kiểm tra offline bằng Java 21 từ `backend/`: `./mvnw -o -B -ntp -Dtest=GeminiDailyLimitTest,ChatProviderDefaultTest,GeminiChatModelTest,GeminiChatHttpTest,GeminiChatMissingKeyHttpTest,HealthControllerTest test`. Các test Gemini dùng HTTP loopback giả và H2 riêng, không gọi Google; không thay thế kiểm tra chất lượng model thật. Cấu hình test (`src/test/resources/application.properties`) đặt `app.ai-chat-provider=none` và `app.ai-criteria-provider=none`; các suite HTTP tự cấp model giả `ScriptedChatModel`/`ScriptedCriteriaParser` (không gọi mạng, kiểm qua cùng `ChatContract`/`CriteriaExtractionContract`), test Gemini tự chọn provider, còn `ChatProviderDefaultTest` kiểm mặc định production. Proof trình duyệt chat chạy thật: `run-browser.py --ai-chat --gemini-key-env-file backend/.env.local` (chỉ nạp dòng `GEMINI_API_KEY`); runner luôn ghi provider tường minh.
