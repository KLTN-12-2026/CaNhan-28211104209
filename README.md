# KDrive — Hệ thống quản lý cho thuê xe tự lái

**Đề tài:** Xây dựng hệ thống quản lý cho thuê xe tự lái tích hợp AI tư vấn phương tiện và hành trình.

**Sinh viên:** Nguyễn Văn Thanh — **MSSV:** 28211104209.

**Giảng viên hướng dẫn:** ThS. Nguyễn Thanh Trung.

**Hình thức:** Khóa luận tốt nghiệp cá nhân.

## Giới thiệu

Tôi phát triển KDrive để giải quyết bài toán quản lý thuê xe tự lái theo mô hình doanh nghiệp có nhiều chi nhánh. Phạm vi bao gồm tìm và đặt xe, xử lý giao nhận, quản lý hồ sơ thuê và hỗ trợ khách hàng lựa chọn phương tiện, hành trình.

Tôi sử dụng AI hỗ trợ phân tích yêu cầu, đề xuất giải pháp, viết và rà soát mã nguồn, xây dựng kiểm thử và biên soạn tài liệu. Tôi chịu trách nhiệm lựa chọn giải pháp, kiểm tra và giải thích kết quả sử dụng trong đồ án. AI hỗ trợ phát triển được phân biệt với tính năng AI phục vụ khách hàng của hệ thống.

## Mốc C — Frontend và tích hợp hệ thống

Repository khoa được tạo sau khi đề tài đã được phát triển tại môi trường cá nhân. Mốc C bổ sung frontend, assets và hướng dẫn tích hợp trên nền backend/database Mốc B; đây không phải thời điểm bắt đầu lập trình.

Bản công bố gồm frontend React/Vite và backend Spring Boot. Chạy API mode để sử dụng dữ liệu từ MySQL; demo mode chỉ mô phỏng giao diện. Mã nguồn có các chức năng tùy chọn, không đồng nghĩa tất cả dịch vụ ngoài đã được cấu hình hoặc nghiệm thu.

## Lấy mã và chuẩn bị môi trường

Các lệnh dưới đây dùng Git Bash trên Windows; cần cài Git for Windows, Node.js/npm, JDK 21 và MySQL 8 trước. Repository không cung cấp sẵn database hoặc dependency của máy phát triển.

```bash
git clone https://github.com/KLTN-12-2026/CaNhan-28211104209.git
cd CaNhan-28211104209
node --version
npm --version
java -version
```

`java -version` phải là 21. Nếu có nhiều JDK, đặt `JAVA_HOME` trỏ tới thư mục JDK 21 thực tế và thêm `$JAVA_HOME/bin` vào `PATH` trong terminal chạy backend. Dùng dấu nháy khi đường dẫn có khoảng trắng; không sao chép nguyên đường dẫn ví dụ của máy khác.

Chuẩn bị database/tài khoản MySQL và `backend/.env.local` theo hướng dẫn bên dưới. Frontend chỉ chạy độc lập ở demo mode; API mode cần backend/MySQL sẵn sàng.

## Chạy backend

Yêu cầu JDK 21, Maven Wrapper và MySQL 8. Chuẩn bị database và biến môi trường theo [hướng dẫn database](database/README.md).

Từ thư mục gốc, dùng Git Bash:

```bash
bash scripts/run-backend-gitbash.sh
```

Script kiểm tra Java/cổng, build rồi chạy backend. Nó không tự tạo hoặc khởi động MySQL. Endpoint kiểm tra dịch vụ: `http://127.0.0.1:8080/api/v1/health` khi dùng cổng mặc định.

Chạy kiểm thử và đóng gói:

```bash
cd backend
bash ./mvnw verify
```

Một số test cần fixture MySQL riêng hoặc dịch vụ định tuyến và có thể bị bỏ qua khi thiếu cấu hình. Test H2, build hoặc health thành công không thay thế kiểm chứng MySQL và toàn luồng.

## Chạy frontend và tích hợp

Cài Node.js và npm (môi trường kiểm tra: Node.js 24.11.0, npm 11.6.1), JDK 21 và MySQL 8. Clone repository không thay thế bước cài môi trường. Maven Wrapper tải Maven/dependency ở lần chạy đầu; `npm ci` cần truy cập registry.

Sau khi backend sẵn sàng, mở terminal Git Bash thứ hai tại thư mục repository:

```bash
cd frontend
npm ci
cp .env.example .env.local
cd ..
bash scripts/run-frontend-gitbash.sh
```

Mở `http://127.0.0.1:5173`. Script dùng API mode, proxy `/api/v1` sang backend mặc định `127.0.0.1:8080`. Không đặt mật khẩu hoặc API secret vào biến `VITE_*`. Cấu hình mẫu frontend không chứa tài khoản thật.

- Tạo tài khoản Admin/Staff/User để đăng nhập theo mục [Tài khoản dùng thử](#tài-khoản-dùng-thử); seed chỉ bật khi chủ động cấu hình và không dùng mật khẩu thật.
- Cổng bận: dừng đúng tiến trình của mình hoặc chọn cổng khác và đồng bộ CORS/proxy; không tắt dịch vụ của dự án khác.
- Backend chưa sẵn sàng: kiểm tra cấu hình MySQL và health trước; frontend API không tự dùng dữ liệu demo để che lỗi.
- Chi tiết PowerShell, demo/API và kiểm thử: [frontend README](frontend/README.md).
- Chạy `npm test`, `npm run lint`, `npm run build` trong `frontend`. Build không thay thế kiểm thử nghiệp vụ trên trình duyệt.
- Ctrl+C ở từng terminal để dừng dịch vụ đã khởi động. Scripts không tự khởi động hoặc xóa MySQL.

### Một lệnh, bật sẵn cọc QR DEMO và AI (máy local tự kiểm thử)

Cần JDK **21** (script đọc `JAVA_HOME`, hoặc `KDRIVE_JAVA_HOME` nếu muốn dùng JDK khác) và Python **3**. `backend/.env.local` cần thêm `EMAIL_OTP_SECRET` (ít nhất 32 byte) và `MAIL_MODE` như trong [hướng dẫn database](database/README.md); thiếu hai biến này backend dừng khi khởi động.

```bash
python scripts/operations/start-local-full.py
```

Trên Windows có thể bấm đúp `scripts/start-local-full.cmd`. Script đọc `backend/.env.local` và bật sẵn `DEPOSIT_ENABLED=true`, `DEPOSIT_METHOD=DEMO_QR_MANUAL`, `AI_RECOMMENDATION_ENABLED=true`, `RENTAL_BALANCE_ENABLED=true`, `RETURN_POLICY_ENABLED=true` (chỉ áp cho đơn tạo mới), `MAIL_MODE=dev-log` (mã OTP xác minh email ghi vào log backend, không gửi email thật). Chọn gửi email thật bằng `--mail smtp` theo [hướng dẫn xác minh email](docs/modules/email-verification.md). Tùy chọn `--mail` quyết định chế độ gửi. Với các cờ còn lại, thứ tự ưu tiên: biến trong terminal, rồi `.env.local`, rồi mặc định của script; muốn tắt một tính năng thì đặt cờ đó `=false` trong `.env.local`. `application.yml` giữ mặc định tắt.

Trình tự chạy:

1. Trợ lý mặc định dùng Gemini với khóa `GEMINI_API_KEY` trong `.env.local`; thiếu khóa thì script cảnh báo (không in khóa) và trợ lý trả 503, khách vẫn dùng biểu mẫu. `AI_CHAT_PROVIDER`/`AI_CRITERIA_PROVIDER` chỉ nhận `gemini` hoặc `none` (tắt); giá trị khác thì script dừng trước khi khởi động gì. Script không kiểm hay khởi động Ollama.
2. Build lại JAR khi JAR thiếu hoặc cũ hơn source. Bước này bỏ qua test nên không thay `./mvnw verify`.
3. Chạy backend bằng JDK 21, in provider và trạng thái của chat/đọc nhu cầu từ health, rồi chạy Vite ở chế độ API, chờ health cả hai.
4. In địa chỉ `http://127.0.0.1:5173` và thư mục log `.runtime/local-full/<thời điểm>/`.

Ctrl+C chỉ dừng các tiến trình do script khởi động.

Script dừng với thông báo, không dừng dịch vụ khác, khi:

- thiếu `DB_URL`/`DB_USER`/`DB_PASSWORD`/`JWT_SECRET`/`EMAIL_OTP_SECRET`, hoặc `JWT_SECRET` ngắn hơn 32 ký tự, `EMAIL_OTP_SECRET` ngắn hơn 32 byte;
- `DB_URL` trỏ cổng 3306;
- MySQL chưa mở (script không khởi động Docker);
- cổng 8080/5173 đang bận.

Script không in secrets. Đơn mới tạo trong lúc chạy sẽ lưu chính sách cọc QR DEMO; đơn cũ giữ chính sách đã lưu. VNPAY cần merchant thật. Vẽ tuyến/hành trình cần OSRM: bật container OSRM trước (script không khởi động Docker), rồi chạy với `--routing` để bật `AI_ROUTING_ENABLED=true`; thiếu OSRM ở 127.0.0.1:5000 thì script dừng với thông báo. Tùy chọn: `--routing`, `--skip-build`, `--rebuild`, `--env-file`, `--backend-port`, `--frontend-port`.

## Cấu hình ảnh hiện trạng và giấy tờ xe

- `CONDITION_PHOTO_DIRECTORY`: thư mục riêng lưu ảnh hiện trạng, mặc định `../.runtime/private-condition-photos` tính từ thư mục chạy backend; không phục vụ như tài nguyên tĩnh.
- `CONDITION_PHOTOS_REQUIRED=true` (mặc định): yêu cầu đủ ảnh khi giao/nhận trả và phản hồi của khách cho bộ ảnh trước giao mới nhất. Xem [ảnh hiện trạng xe](docs/modules/condition-photos.md).
- `VEHICLE_DOCUMENTS_REQUIRED=true` (mặc định): kiểm tra hạn đăng kiểm và bảo hiểm bắt buộc đến hết chuyến; xe chưa nhập giấy tờ không đủ điều kiện cho thuê.

Khi chạy bằng script Git Bash, export các biến này trong terminal trước khi chạy backend. Launcher Python đọc cấu hình từ môi trường và file env theo thứ tự ưu tiên nêu trên. Không tắt điều kiện để bỏ qua hồ sơ thiếu khi vận hành.

## Tài khoản dùng thử

Repository không chứa tài khoản hay mật khẩu dùng chung. Admin đầu tiên chỉ được tạo bằng seed; trên web không có cách đăng ký Admin hoặc Staff.

1. Với database **mới, chưa có tài khoản nào**, thêm vào `backend/.env.local`:

   ```dotenv
   SEED_ENABLED=true
   SEED_PASSWORD=<mat_khau_tu_dat_it_nhat_12_ky_tu>
   ```

2. Khởi động backend như trên. Ở lần khởi động đầu, seed tạo bốn tài khoản dùng chung mật khẩu `SEED_PASSWORD` bạn đặt, đăng nhập được ngay (không cần mã xác minh email):

   | Email | Vai trò | Phạm vi |
   |---|---|---|
   | `admin@example.test` | Admin | Quản lý tài khoản, xe, danh mục, chi nhánh, tuyến và báo cáo |
   | `staff.dn@example.test` | Staff | Chi nhánh "Đà Nẵng · mẫu" |
   | `staff.hn@example.test` | Staff | Chi nhánh "Hà Nội · mẫu" |
   | `user@example.test` | User | Khách hàng mẫu |

   Seed cũng tạo hai chi nhánh mẫu, các tuyến nhận/trả giữa chúng và ba xe mẫu để thử đặt xe.

3. Sau lần khởi động đầu, có thể đặt lại `SEED_ENABLED=false`. Seed tự bỏ qua khi database đã có tài khoản; không dùng seed để reset dữ liệu hay đổi mật khẩu.

- Khách hàng khác tự đăng ký trên web (vai trò User, xác minh email bằng mã OTP; với `MAIL_MODE=dev-log` mã nằm trong log backend).
- Admin tạo thêm tài khoản Staff và phân công chi nhánh trong mục "Quản lý tài khoản".
- Tài khoản và `SEED_PASSWORD` chỉ dùng thử trên máy của bạn; không dùng cho môi trường có dữ liệu thật và không đưa mật khẩu vào Git.

## Nhóm người sử dụng

| Actor | Trách nhiệm |
|---|---|
| Guest | Xem, tìm kiếm xe và thông tin công khai; đăng ký, đăng nhập |
| User | Quản lý hồ sơ, GPLX, đơn thuê và chứng từ của mình; đánh giá, báo sự cố; sử dụng tính năng tư vấn theo phạm vi |
| Staff | Xử lý đơn và giao nhận xe theo chi nhánh được phân công |
| Admin | Quản lý tài khoản, xe, danh mục, chi nhánh, tuyến và báo cáo vận hành |

Guest là người chưa đăng nhập, không phải role lưu trong tài khoản. Admin không mặc định kế thừa quyền giao nhận của Staff.

## Công nghệ và tổ chức

| Thành phần | Lựa chọn |
|---|---|
| Frontend | React/Vite SPA |
| Backend | Java 21, Spring Boot modular monolith, REST API |
| Xác thực | Spring Security và JWT |
| Database | MySQL; Flyway quản lý migration |
| Persistence | Spring Data JPA/Hibernate, adapter truy cập dữ liệu theo module |
| AI và tuyến đường | Gọi qua backend; dữ liệu đầu ra phải được kiểm tra theo nghiệp vụ |

Backend quyết định giá, quyền truy cập, lịch xe và trạng thái giao dịch. Hệ thống không dùng kiến trúc microservices. Source có thử nghiệm cọc VNPAY Sandbox và QR DEMO thủ công, mặc định tắt; không dùng để thu tiền thật. Hóa đơn không chứng minh đã thanh toán.

## Tài liệu

| Tài liệu | Nội dung |
|---|---|
| [Phạm vi hệ thống](docs/requirements/system-scope.md) | Bài toán, actor, nhóm nghiệp vụ và giới hạn |
| [Kiến trúc hệ thống](docs/architecture/system-architecture.md) | Các thành phần, phân tầng và nguyên tắc toàn vẹn dữ liệu |

## Các mốc đồng bộ tiếp theo

Các lượt sau tập trung sửa lỗi, kiểm thử, đánh giá AI và hoàn thiện tài liệu theo góp ý. Những phần đã có được phân biệt với công việc mới.

## Chức năng tùy chọn

- [Cọc sandbox và QR DEMO](docs/modules/booking-deposit.md): chỉ thử nghiệm; không coi QR DEMO hoặc kiểm thử giao thức nội bộ là thanh toán ngân hàng thật.
- [Chính sách trả xe](docs/modules/return-policy.md): snapshot và xác nhận chính sách, mặc định tắt; chưa đồng nghĩa quy trình thu phí trả muộn đã hoàn chỉnh.
- AI và định tuyến cần cấu hình, dữ liệu và dịch vụ tương ứng. Gọi mô hình có sẵn không phải tự huấn luyện mô hình.
- Script khởi động chỉ nạp các biến kết nối, JWT, cổng và seed được hỗ trợ từ `.env.local`. Các cờ tùy chọn phải export trong shell theo tài liệu chức năng; không mặc định mọi biến trong file env đều được nạp.

## Hướng dẫn kiểm thử

Xem [kiểm thử backend](docs/testing/backend.md) để phân biệt H2, MySQL, fixture chuyên biệt và giới hạn tái chạy của bản công bố. Repo cung cấp runner và snapshot cho migration/history; các ca guard hoặc dịch vụ ngoài vẫn cần fixture riêng. Không suy toàn bộ native suite đạt từ build mặc định.
