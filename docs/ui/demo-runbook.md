# Runbook demo KDrive

Hướng dẫn chuẩn bị và trình diễn hệ thống trên máy local, ở chế độ API: dữ liệu thật từ backend và MySQL, trợ lý dùng Gemini (cần Internet và khóa), tuyến đường dùng OSRM cục bộ. Tài liệu chỉ mô tả cách chạy và kịch bản. Cách cấu hình chi tiết xem [frontend README](../../frontend/README.md), [chat Gemini](../modules/gemini-chat.md) và [OSRM cục bộ](../modules/local-ai-routing.md).

## 1. Trước buổi demo (khoảng 10 phút)

1. **Internet và hạn mức Gemini.** Trợ lý gọi Gemini `gemini-3.5-flash-lite` (gói miễn phí, KDrive tự dừng ở 450 lượt/ngày và 12 lượt/phút, dùng chung cho chat, đọc nhu cầu và lời giải thích hành trình; ngày đổi lúc 00:00 giờ Pacific, khoảng 15:00 giờ Việt Nam). Tránh chạy đo/kiểm thử thật ngay trước buổi demo.
2. **Docker Desktop đang chạy.** Kiểm tra container MySQL của website (cổng `127.0.0.1:33385`):
   ```powershell
   docker ps --format "{{.Names}} {{.Status}} {{.Ports}}"
   ```
   Nếu container đang dừng thì `docker start <tên container MySQL của website>`. Không dùng MySQL của dự án khác (cổng 3306) và không chạy test ghi dữ liệu vào cơ sở dữ liệu này.
3. **OSRM cục bộ** (chỉ cần cho phần hành trình): container OSRM của website phải nghe ở `127.0.0.1:5000`. Kiểm tra cổng 5000 còn trống rồi `docker start <tên container OSRM cục bộ>`. Đây là container dành cho website, không phải pool test.

## 2. Khởi động ứng dụng

Backend đọc biến môi trường, không tự đọc file `.env`. Script Git Bash nạp `backend/.env.local` (bị Git bỏ qua). Ngoài kết nối cơ sở dữ liệu và JWT, file này cần các cờ AI:

| Biến | Giá trị khi demo | Ghi chú |
|---|---|---|
| `GEMINI_API_KEY` | khóa Google AI Studio | chat, đọc nhu cầu và lời giải thích hành trình; không in, không commit. Thiếu khóa: trợ lý trả 503, hành trình dùng lời giải thích mẫu |
| `AI_CHAT_PROVIDER`, `AI_CRITERIA_PROVIDER` | mặc định `gemini` | chỉ nhận `gemini` hoặc `none` (tắt); Qwen cục bộ đã gỡ ngày 05/12/2026 |
| `MAIL_MODE` | `dev-log` | bắt buộc đặt tường minh, nếu thiếu backend không khởi động |
| `AI_RECOMMENDATION_ENABLED` | `true` | gợi ý xe |
| `AI_ROUTING_ENABLED` | `true` | xem trước tuyến; hành trình còn cần OSRM ở bước 1.3 |
| `AI_DAILY_LIMIT` | mặc định 10 | số lượt hỏi mỗi ngày của một khách |
| `SEED_ENABLED` | chỉ `true` khi cơ sở dữ liệu còn trống | seed không ghi đè dữ liệu có sẵn |

Mở hai terminal Git Bash tại thư mục gốc repository:

```bash
# Terminal 1 — backend (JDK 21)
export JAVA_HOME='/e/Tools/Java/jdk-21.0.12.1+1'; export PATH="$JAVA_HOME/bin:$PATH"
bash scripts/run-backend-gitbash.sh
```

```bash
# Terminal 2 — frontend (API mode, http://127.0.0.1:5173)
bash scripts/run-frontend-gitbash.sh
```

Kiểm tra nhanh:
- `http://127.0.0.1:5173/api/v1/health` trả `UP` và liệt kê các cờ AI đã bật. `readiness=NOT_CHECKED` nghĩa là chưa gọi thử provider, không phải lỗi.
- Đăng nhập được bằng tài khoản khách.
- Hỏi trợ lý một câu đơn giản để chắc khóa Gemini và mạng hoạt động (mỗi câu tính vào hạn mức Gemini).

## 3. Tài khoản

Seed tạo bốn vai trò: khách (`user@example.test`), Staff Đà Nẵng (`staff.dn@example.test`), Staff Hà Nội (`staff.hn@example.test`), Admin (`admin@example.test`). Mật khẩu là giá trị `SEED_PASSWORD` đã cấu hình; không ghi mật khẩu vào slide hay tài liệu.

## 4. Kịch bản demo đề xuất (khoảng 15 phút)

1. **Guest:** xem trang chủ, duyệt xe, lọc và xem chi tiết xe. Bấm đặt xe → chuyển sang đăng nhập.
2. **Khách đặt xe:** khai GPLX trong hồ sơ, chọn ngày, chi nhánh nhận và trả (cùng hoặc khác chi nhánh), kiểm tra báo giá. Backend tính giá, lịch và kiểm GPLX. Gửi đơn, xem trạng thái chờ.
3. **Staff chi nhánh nhận:** xác nhận đơn (sinh hợp đồng), ghi nhận cọc thử nghiệm, lập biên bản giao xe có đối chiếu GPLX.
4. **Staff chi nhánh trả:** nhận xe, hoàn tất đơn (sinh hóa đơn snapshot). Đăng nhập Staff chi nhánh khác để thấy quyền bị giới hạn.
5. **Khách:** đánh giá đơn đã hoàn tất. **Admin:** kiểm duyệt đánh giá, xem báo cáo vận hành, quản lý xe và chi nhánh.
6. **Trợ lý AI (khách đã đăng nhập):**
   - hỏi một quy định, ví dụ về cọc hoặc hủy đơn → câu trả lời kèm nguồn trong kho kiến thức;
   - nói nhu cầu thuê xe có số người, ngày và chi nhánh → trợ lý tìm xe hoặc hỏi thêm thông tin còn thiếu → mở xe được gợi ý → kiểm tra giá;
   - ca từ chối: nhờ đặt hộ, hỏi chuyện ngoài lề, hoặc gửi kèm số điện thoại → trợ lý từ chối hoặc chặn.
7. **Hành trình một ngày (cần OSRM):** chọn ngày, khung giờ và điểm tham quan đầu tiên, không chọn trạm → hệ thống tự chọn và sắp các điểm còn lại → xem trước lộ trình (thời gian, quãng đường từng chặng), lưu, rồi mở lại trong danh sách. Nếu chọn trạm nhận xe, lộ trình tính thêm chặng từ trạm (và quay về nếu chọn) nhưng chỉ xem trước, không lưu được. Bật "Có nghỉ trưa" trong Tùy chọn thêm → timeline có dòng nghỉ trưa 60 phút, cũng chỉ xem trước. Trong Tùy chọn thêm có thể đặt "Phải ghé" (tối đa 2) hoặc "Bỏ qua" cho từng địa điểm → lịch chứa đủ điểm phải ghé (được đánh dấu) và vẫn lưu được. Ô điểm đầu có lựa chọn "Để hệ thống chọn" → lịch ghi "Điểm đầu do hệ thống chọn: …" kèm các điểm đã thử. Khung giờ quá ngắn → hệ thống báo không lập được lịch, không có nút lưu.

## 5. Sự cố thường gặp

| Hiện tượng | Nguyên nhân thường gặp | Cách xử lý |
|---|---|---|
| Trợ lý trả 503 | thiếu/sai `GEMINI_API_KEY`, mất Internet, Gemini lỗi, hoặc provider đặt `none` | kiểm `/api/v1/health` (`ai.chat.readiness`), sửa biến môi trường hoặc mạng, rồi khởi động lại backend |
| Trợ lý báo hết lượt Gemini hôm nay | đã dùng hết 450 lượt chung của KDrive hoặc Google trả 429 | chờ sang ngày Pacific hoặc dùng trang Tìm xe; hành trình vẫn có lời giải thích mẫu |
| Trợ lý trả 429 | đang có một yêu cầu AI khác chạy (mỗi lần chỉ một lượt suy luận) | chờ câu trước xong |
| Hết lượt hỏi | đã dùng hết `AI_DAILY_LIMIT` trong ngày | đổi tài khoản khách hoặc tăng giới hạn cho buổi demo |
| Hành trình báo tuyến không khả dụng | OSRM không chạy ở cổng 5000 | khởi động container OSRM cục bộ |
| Báo giá trả 400 về GPLX | khách chưa khai GPLX hoặc GPLX không phù hợp xe | khai GPLX trong hồ sơ |
| Frontend báo lỗi API | backend chưa sẵn sàng hoặc sai cổng proxy | kiểm tra `/api/v1/health` qua cổng 5173 |

## 6. Sau buổi demo

Ctrl+C ở từng terminal backend và frontend. Có thể dừng container OSRM cục bộ; giữ nguyên container MySQL và dữ liệu của website.
