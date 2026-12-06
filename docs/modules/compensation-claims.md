# Bồi thường sự cố

Giữ vòng đời OPEN → ASSESSED → CLAIMED → DISPUTED → ASSESSED → CLOSED. Thiệt hại, chi trả bên khác và khoản yêu cầu tách riêng; không tự trừ cọc, không thay hóa đơn. Thông báo phạt nguội chỉ chuyển sang khoản yêu cầu sau khi Admin ghi công ty nộp thay.

Admin gửi `POST /api/v1/incidents/{id}/actions` với `next=CLAIMED`, `version`, `note` và `claimDueDate` (ngày ISO). Khoản yêu cầu dương bắt buộc hạn trả sau ngày hiện tại ở Asia/Ho_Chi_Minh. Hạn trả được ghi cùng nhật ký. Khi khách phản hồi và hồ sơ được đánh giá lại, lần gửi CLAIMED tiếp theo phải đặt lại hạn trả và gửi thông báo mới.

`GET /api/v1/incidents/my-claims` chỉ cho USER hiện tại, trả `{claims: [{incident, vehicleId, vehicleName}], debt: {count, total}}`. Không nhận userId. Danh sách gồm hồ sơ đã có hạn trả, kể cả đang phản hồi hoặc đã đóng, để khách theo dõi lịch sử. `incident.claim` có `dueDate`, `paymentStatus`, `paymentEvidence`, `settledAt`, `emailSentAt`; dữ liệu cũ có các trường null.

Email dùng TextEmailSender sau commit trong giao dịch riêng; lỗi sender không hủy CLAIMED, không log địa chỉ/nội dung/lỗi thô. Chỉ lưu `claimEmailSentAt` sau gửi thành công. Staff thuộc chi nhánh nhận/trả hoặc Admin được `POST /api/v1/incidents/{id}/resend-claim` với `{version}` khi yêu cầu còn CLAIMED, chưa xử lý và chưa gửi thành công. Cần GET lại để biết version/trạng thái gửi cuối. Email đồng bộ sau commit có thể làm request chậm theo timeout SMTP; chưa có hàng đợi hoặc cam kết exactly-once. Email phạt và bồi thường hiển thị thời điểm `dd/MM/yyyy HH:mm` giờ Việt Nam, ngày `dd/MM/yyyy`, tiền có phân cách nghìn và VND.

`POST /api/v1/incidents/{id}/claim-payment` nhận `{next, version, amount, evidence}`:

- Staff của chi nhánh nhận/trả hoặc Admin chọn `CUSTOMER_PAID`: `amount` phải bằng đúng khoản yêu cầu; `evidence` bắt buộc, tối đa 1500 ký tự.
- Chỉ Admin chọn `WAIVED`: bắt buộc lý do trong `evidence`; không cần amount.
- Hồ sơ phải có khoản dương ở ASSESSED/CLAIMED/DISPUTED chưa thu/miễn. Thiếu version bị 400, version cũ hoặc đã xử lý bị 409. Mỗi thao tác ghi incident_events, người thao tác, số tiền, thời điểm và căn cứ. Khoản đã thu/miễn chỉ được đóng hồ sơ, không đánh giá lại/thu lặp. Admin không được đóng khoản dương chưa thu/miễn.

Hoàn tất đơn bị 409 khi còn khoản dương ASSESSED/CLAIMED/DISPUTED chưa thu/miễn. Các điều kiện hoàn tất khác vẫn áp dụng.

Công nợ tính động: khoản dương CLAIMED, ngày hiện tại tại Việt Nam lớn hơn hạn trả, chưa thu/miễn. Ngày hạn chưa quá hạn; DISPUTED không thuộc công nợ theo định nghĩa này. `POST /bookings` bị 409 với `code=ACCOUNT_HAS_DEBT` và câu báo số khoản/tổng tiền. Guard trong security do operation triển khai; booking không phụ thuộc operation. Không chặn đăng nhập, xem đơn cũ hoặc trả xe. Sau thu/miễn, khoản tương ứng không còn tính công nợ. Khoản phạt công ty nộp thay đã CLAIMED cũng tính như vậy. Khoản trễ ngoài phạm vi chức năng này.

Frontend API hiển thị yêu cầu và cảnh báo công nợ trong hồ sơ; Staff/Admin xử lý ở chi tiết đơn. Demo không gọi các endpoint này. Flyway V19 chỉ thêm cột trên incident_cases, không thêm bảng hoặc thay migration cũ.
