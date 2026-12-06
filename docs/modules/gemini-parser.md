# Đọc nhu cầu thuê xe bằng Gemini

Từ G2 (03/12/2026), `POST /api/v1/ai/criteria/parse` (trang gợi ý xe) mặc định dùng Gemini `gemini-3.5-flash-lite` trên gói miễn phí của Google AI Studio. Qwen cục bộ đã gỡ ngày 05/12/2026 (RM-QWEN); đặt `none` để tắt. Provider lỗi thì trả lỗi và hướng khách dùng biểu mẫu, không chuyển sang provider khác.

## Cấu hình

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `AI_CRITERIA_PROVIDER` | `gemini` | Chỉ nhận `gemini` hoặc `none`; giá trị khác (kể cả `qwen` cũ) làm khởi động thất bại. `none` trả 503 "Chưa bật đọc nhu cầu bằng AI; hãy dùng biểu mẫu." |
| `GEMINI_API_KEY` | rỗng | Khóa dùng chung với chat. Thiếu khóa thì ứng dụng vẫn chạy, health báo `ai.criteria.readiness=NOT_CONFIGURED` và mỗi lần đọc nhu cầu trả 503 "Chưa cấu hình khóa Gemini để đọc nhu cầu; hãy dùng biểu mẫu." mà không gửi gì đi |
| `GEMINI_CHAT_MODEL` | `gemini-3.5-flash-lite` | Một model chung cho chat và đọc nhu cầu |
| `GEMINI_ITINERARY_MODEL`, `AI_ITINERARY_EXPLANATION` | `gemini-3.5-flash-lite`, `gemini` | Lời giải thích hành trình (G4); `template` không gọi Gemini, xem [ai-itinerary.md](ai-itinerary.md) |
| `GEMINI_DAILY_LIMIT`, `GEMINI_PER_MINUTE_LIMIT` | `450`, `12` | Bộ đếm Gemini dùng chung cho chat, đọc nhu cầu và lời giải thích hành trình, xem [gemini-chat.md](gemini-chat.md) |

`app.gemini-parser-enabled` và `GEMINI_MODEL` cũ đã bỏ. Khóa chỉ đặt trong môi trường backend, không đặt ở frontend, URL, Git hoặc log; Spring không tự đọc `backend/.env.local`, launcher phải nạp biến môi trường.

## Hợp đồng

Gemini dùng `CriteriaExtractionContract`: system prompt, JSON Schema động và bước đọc kết quả; model giả trong test (`ScriptedCriteriaParser`) đọc qua cùng hợp đồng này.

- Khi service truyền danh sách chi nhánh khách đã nhắc, model chọn `decision` cho cả câu: `RENTAL` (điền extraction), `CONFLICT` (trả `NEEDS_CLARIFICATION` với `conflicts`) hoặc `OUT_OF_SCOPE`.
- Schema giới hạn tên chi nhánh trong danh sách, khóa các tiêu chí khách đã nói rõ (`StatedCriteria`), ngân sách tường minh (`ExplicitBudget`) và hộp số (`TransmissionPreference`).
- Kết quả bị từ chối nếu có field ngoài hợp đồng, field trùng, số thập phân ở trường số nguyên, ngày sai hoặc enum sai; khi đó endpoint trả 503 hướng sang biểu mẫu.
- Đầu ra không chứa giá, tình trạng xe hay mã xe. Backend vẫn đối chiếu danh mục và quy tắc đặt xe; khách phải xem lại bản nháp trước khi xin gợi ý.

Gemini nhận schema qua `generationConfig.responseJsonSchema`. Google từ chối `enum` trên kiểu số nguyên (HTTP 400, kiểm tra 03/12/2026), nên trước khi gửi, số nguyên cố định được đổi thành `minimum` = `maximum`, enum chỉ có null thành `type: null`, và `oneOf` thành `anyOf`. Các ràng buộc khác giữ nguyên.

## Vận chuyển và giới hạn

- Host cố định `generativelanguage.googleapis.com`, model theo mẫu `gemini-*`, khóa gửi bằng header `x-goog-api-key`, không theo redirect, không tools và không tự thử lại.
- Yêu cầu: input tối đa 1000 ký tự, một candidate, temperature 0.1, maxOutputTokens 1024. Body trả về tối đa 32 KiB; nội dung JSON tối đa 4096 ký tự.
- Chỉ nhận một candidate `STOP` với một text part (cho phép thêm `thoughtSignature` dạng chuỗi). Bị chặn, `MAX_TOKENS`, tool part, nhiều candidate hoặc JSON hỏng đều trả 503.
- Hết lượt ngày hoặc phút của bộ đếm chung trả 429 trước khi gửi; Google trả 429 thì endpoint cũng trả 429. Thông báo không chứa khóa hoặc nội dung lỗi gốc của Google.
- Lỗi provider, hết thời gian hoặc thiếu khóa không trừ lượt hỏi trong ngày của khách (10 lượt, `AI_DAILY_LIMIT`).
- Chẩn đoán ghi `Provider.GEMINI` cùng nguyên nhân (`SUCCESS`, `DISABLED`, `QUOTA`, `DAILY_LIMIT`, `SCHEMA_INVALID`...).

## Kiểm chứng

Từ `backend/` với JDK 21: `./mvnw -o -B -ntp -Dtest=GeminiCriteriaParserTest,GeminiCriteriaMissingKeyHttpTest,CriteriaProviderSelectionTest,CriteriaExtractionServiceTest,GeminiCriteriaCapacityHttpTest,CriteriaDiagnosticsSinkTest test`. Các test Gemini dùng HTTP loopback giả và H2 riêng, không gọi Google. Kiểm thật một lượt (tốn hạn mức): đặt `GEMINI_API_KEY` trong môi trường tiến trình (không in ra) rồi chạy `-Dtest=GeminiCriteriaLiveIT`; test này không thuộc `verify`.

Tham khảo [Gemini API keys](https://ai.google.dev/gemini-api/docs/api-key), [GenerateContent REST](https://ai.google.dev/api/generate-content), [structured outputs](https://ai.google.dev/gemini-api/docs/structured-output).
