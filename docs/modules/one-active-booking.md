# Một tài khoản, một xe trong cùng khoảng thuê

Mỗi tài khoản USER chỉ có tối đa một đơn còn hiệu lực trùng khoảng thuê, kể cả khi chọn hai xe khác nhau. Quy tắc xét tài khoản, không đối chiếu GPLX giữa các tài khoản. STAFF/ADMIN không tạo đơn thuê thay khách.

## Đơn và khoảng thời gian được xét

- PENDING chỉ tính khi `expires_at > now`; đúng hạn hết giữ đã không còn tính.
- CONFIRMED và IN_PROGRESS còn hiệu lực; bỏ qua chính đơn đang xác nhận.
- CANCELLED, REJECTED, RETURNED và COMPLETED không chặn theo tài khoản. Lịch xe vẫn có quy tắc giữ xe riêng.
- Hai khoảng trùng khi `start < other.end && other.start < end`, dùng `start_at`/`end_at` đã lưu. Hai mốc chạm nhau không trùng. Đơn theo ngày giữ hết ngày trả tại Việt Nam, nên ngày trả của đơn trước vẫn có thể trùng ngày nhận của đơn sau; không chỉ so số ngày tính tiền.
- IN_PROGRESS quá hạn theo `SchedulePolicy.isOverdue` chặn mọi đơn mới, kể cả khoảng thuê trong tương lai, cho đến khi trả xe. Đơn theo ngày quá hạn từ 00:00 ngày kế tiếp ngày trả tại Việt Nam; đơn cũ tính theo `end_at`.

## API và giao diện

Backend kiểm tra tại báo giá, tạo đơn, Staff xác nhận và xác nhận cọc. Báo giá chỉ cảnh báo sớm, không giữ khóa hoặc bảo đảm tạo đơn thành công. Tạo đơn luôn kiểm tra lại. Đường xác nhận cọc vẫn giữ quy tắc ghi nhận tiền bền vững và hoàn khoản không áp dụng của [chính sách cọc](booking-deposit.md).

Khi vi phạm, API trả HTTP 409 với `code: ACTIVE_BOOKING_OVERLAP` và `message` tiếng Việt chứa mã đơn cùng khoảng ngày `dd/MM/yyyy` theo Asia/Ho_Chi_Minh. Chỉ xét đơn của chủ tài khoản, không đưa dữ liệu đơn người khác vào thông báo. Trang đặt xe hiển thị nguyên thông báo backend ở cả báo giá và gửi yêu cầu, xóa báo giá cũ và yêu cầu kiểm tra lại; không tự suy ra điều kiện từ dữ liệu client hoặc dùng dữ liệu demo khi API lỗi.

## Giao dịch và khóa

Tạo đơn, chuyển trạng thái và các thao tác khóa đơn cọc lấy khóa theo thứ tự tài khoản → xe → đơn, sau đó tới bản ghi thanh toán khi cần. Các chuyển trạng thái khác cũng theo thứ tự này vì hủy đơn có thể đi vào luồng cọc. Khóa tài khoản tuần tự hóa yêu cầu của cùng người ngay cả khi hai xe khác nhau.

Tạo đơn, workflow xác nhận và workflow cọc dùng READ_COMMITTED để truy vấn đơn còn hiệu lực thấy dữ liệu đã commit sau khi chờ khóa tài khoản. Tra chủ đơn trước khóa không được giữ một snapshot MySQL cũ cho phép bỏ sót đơn vừa tạo. Không đổi schema, cách tính giá, điều kiện GPLX, lịch xe hoặc state machine.
