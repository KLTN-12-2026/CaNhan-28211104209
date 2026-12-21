# Ảnh hiện trạng xe

Bổ sung 21/12/2026 theo góp ý hội đồng: khách xem được tình trạng thực tế của xe trước khi nhận. Mỗi bộ ảnh gồm 6 góc bắt buộc — phía trước, phía sau, bên trái, bên phải, nội thất, đồng hồ km/xăng — và ghi chú vết trầy xước, móp (không bắt buộc, tối đa 1000 ký tự). Thời điểm của bộ ảnh là lúc máy chủ nhận ảnh, không phải thời điểm chụp đã được xác minh.

## Ba thời điểm chụp

| Bước | Ai chụp | Điều kiện | Kết quả |
|---|---|---|---|
| Kiểm tra tại chi nhánh | Staff chi nhánh hiện tại của xe | Xe không trong chuyến thuê (không có đơn IN_PROGRESS) | Thành hiện trạng xe ngay |
| Trước khi giao | Staff chi nhánh nhận | Đơn CONFIRMED; xe ACTIVE, đang ở chi nhánh nhận, không thuộc chuyến khác | Gắn vào đơn; khách phải phản hồi |
| Khi nhận trả | Staff chi nhánh trả | Đơn IN_PROGRESS | Gắn vào đơn; thành hiện trạng xe khi nhận trả thành công |

Admin không chụp ảnh. Chụp lại trước khi giao tạo lần chụp mới (revision), phản hồi cũ được giữ trong lịch sử và khách phải phản hồi lại.

## Khách phản hồi trước khi nhận xe

Người dùng chốt 21/12/2026: khách chủ đơn xem 6 ảnh của lần chụp mới nhất và chọn **Đúng hiện trạng xe** hoặc **Có điểm khác biệt** (bắt buộc ghi rõ). Mỗi lần chụp chỉ phản hồi một lần. Chưa phản hồi lần chụp mới nhất thì Staff không bàn giao được; có ghi chú khác biệt vẫn bàn giao được và ghi chú nằm trong biên bản giao. Không áp dụng phản hồi khi nhận trả.

## Chặn bàn giao và nhận trả

Khi `app.condition-photos-required` bật (mặc định, biến `CONDITION_PHOTOS_REQUIRED`), giao xe cần bộ ảnh "trước khi giao" của chính đơn và phản hồi của khách cho lần chụp đó; nhận trả cần bộ ảnh "khi nhận trả". Thiếu thì backend từ chối và không đổi trạng thái đơn. Biên bản giao/nhận lưu bản sao bộ ảnh (kèm phản hồi), không sửa được. Đơn giao trước 21/12/2026 có biên bản không kèm ảnh; khi nhận trả vẫn cần chụp ảnh nếu cờ bật.

## Lưu trữ và quyền xem

- Ảnh JPEG/PNG, mỗi ảnh tối đa 5 MB và 30 triệu điểm ảnh; 6 ảnh gửi trong một yêu cầu (tối đa 32 MB). Backend giải mã, thu về tối đa 1600 px cạnh dài và ghi lại JPEG, bỏ metadata/EXIF. Hai ảnh giống hệt nhau bị từ chối.
- Tệp nằm trong thư mục riêng `app.condition-photo-directory` (mặc định `../.runtime/private-condition-photos`), không phục vụ tĩnh. Tệp đã được tham chiếu không bị xóa; tệp của yêu cầu thất bại được dọn.
- Ảnh hiện trạng ở trang xe: chỉ người đã đăng nhập (người dùng chốt 21/12/2026); không hiện người chụp. Ảnh theo đơn: người đọc được đơn (khách chủ đơn, Staff chi nhánh nhận/trả, Admin); chỉ Staff/Admin thấy tên người chụp.
- Bỏ EXIF không xóa nội dung trong ảnh; Staff không chụp người, giấy tờ hoặc đồ cá nhân.

## API (dưới `/api/v1`)

| Phương thức | Đường dẫn | Quyền / dữ liệu |
|---|---|---|
| POST | `/vehicles/{id}/condition` | STAFF chi nhánh hiện tại; multipart `front`, `back`, `left`, `right`, `interior`, `dashboard`, `note` |
| GET | `/vehicles/{id}/condition` | Đã đăng nhập; `current` = `{kind, takenAt, branchId, note, slots}` hoặc null |
| GET | `/vehicles/{id}/condition/{slot}` | Đã đăng nhập; JPEG, `Cache-Control: no-store, private` |
| POST | `/bookings/{id}/condition-photos` | STAFF chi nhánh nhận (CONFIRMED) hoặc chi nhánh trả (IN_PROGRESS); multipart như trên |
| POST | `/bookings/{id}/condition-response` | USER chủ đơn, CONFIRMED; `{revision, agreed, note}` |
| GET | `/bookings/{id}/condition` | Người đọc được đơn; `required`, `awaitingResponse`, `pending`, `handover`, `returned`, `vehicle` |
| GET | `/bookings/{id}/condition/{pending\|handover\|return}/{slot}` | Người đọc được đơn; JPEG |

`slot` là `FRONT`, `BACK`, `LEFT`, `RIGHT`, `INTERIOR`, `DASHBOARD`. Lỗi: 400 thiếu/sai ảnh, ghi chú quá dài, khác biệt không ghi chú, thiếu ảnh khi giao/trả; 403 sai vai trò/chi nhánh; 404 không đọc được đơn hoặc chưa có ảnh; 409 sai trạng thái, xe không có mặt, lần chụp đã đổi, đã phản hồi, khách chưa phản hồi.

## Lưu trong CSDL

V22 thêm ba cột TEXT (JSON), không thêm bảng: `vehicles.condition_photos` (bộ hiện hành), `bookings.condition_set` (bộ của đơn kèm phản hồi và lịch sử phản hồi), `vehicle_handover_records.condition_photos` (bản sao lúc giao/nhận). Ghi dưới khóa tài khoản → xe → đơn như các thao tác giao/hủy.

## Giao diện

Trang chi tiết xe có mục "Ảnh hiện trạng xe" (khách chưa đăng nhập thấy liên kết đăng nhập). Trang chi tiết đơn có mục cùng tên: khách xem ảnh và gửi phản hồi; Staff thấy trạng thái phản hồi và form 6 ảnh; sau giao/trả hiện ảnh lúc giao và lúc nhận trả. Trang Tình trạng đội xe của Staff có nút "Chụp ảnh hiện trạng" cho từng xe.
