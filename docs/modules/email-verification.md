# Xác thực email khi đăng ký

`POST /api/v1/auth/register` tạo `USER` cần xác thực, phát OTP 6 chữ số và vẫn trả JWT để khách vào `/verify-email`. Hai API cần Bearer là `POST /api/v1/auth/email/verify` với `{code}` và `POST /api/v1/auth/email/resend`; verify trả profile mới có `emailVerified`.

Mã có hiệu lực 10 phút, sai tối đa 5 lần và gửi lại tối thiểu sau 60 giây. Hash OTP là HMAC-SHA-256 có domain separation dùng `EMAIL_OTP_SECRET` tối thiểu 32 byte; mã không nằm trong JWT hay response. Mã mới thay mã cũ, còn mã sau khi verify bị xóa. Resend có fixed-window limiter 15 phút: tối đa 5 theo tài khoản và 10 theo `getRemoteAddr()`; địa chỉ này không được coi là IP client đáng tin cậy sau proxy.

`USER` chưa xác thực bị chặn ở service khi tạo booking, tất cả luồng cọc/QR, chat, parse, recommendation, route preview, itinerary preview và đọc/ghi itinerary. API trả 403 `{message, code:"EMAIL_NOT_VERIFIED"}`. Các module booking, payment và ai gọi interface dùng chung `security.VerifiedEmailGuard` (module auth triển khai), nên không phụ thuộc trực tiếp vào auth theo ranh giới module. Không chặn đăng nhập, catalog, quote, profile, GPLX, review hay Staff/Admin. Tài khoản cũ, seed và Staff dùng cờ required=false nên được xem là đã xác thực về mặt hệ thống, không diễn giải đó là bằng chứng họ từng xác thực email.

Lượt này chỉ có `MAIL_MODE=dev-log`; khởi động cần `EMAIL_OTP_SECRET`. `dev-log` bị từ chối ở profile production và chỉ ghi OTP mức WARN với cảnh báo thử nghiệm. `MAIL_MODE=smtp` fail-fast là chưa hỗ trợ trong lượt này; không có dependency SMTP hoặc gửi email thật.
