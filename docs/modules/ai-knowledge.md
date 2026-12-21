# Kho kiến thức Trợ lý KDrive

Trợ lý chỉ được trả lời câu hỏi về dịch vụ KDrive từ các mục kiến thức đã duyệt trong `backend/src/main/resources/ai/kdrive-knowledge.json`. File được nạp một lần khi backend khởi động; file không hợp lệ làm backend dừng khởi động thay vì chạy với kiến thức chưa kiểm tra.

## Cấu trúc

- `version`, `approvedOn` (YYYY-MM-DD): phiên bản và ngày duyệt. Backend tính thêm SHA-256 của file để truy vết câu trả lời theo đúng nội dung đã nạp.
- `answersUnchangedSince` (tùy chọn): phiên bản cũ nhất mà `answer` của các mục đang có vẫn giữ nguyên; lần đổi chỉ thêm câu hỏi mẫu hoặc thêm mục mới thì giữ trường này. Backend không dùng trường này; công cụ chấm điểm chat chấp nhận bộ câu hỏi đánh giá viết cho bất kỳ phiên bản nào từ phiên bản đó đến phiên bản hiện tại. Đổi bất kỳ `answer` nào thì bỏ hoặc cập nhật trường này.
- `hotline`: `number` (chỉ chữ số) và `sample`. Khi `sample` là true, mọi câu trả lời nhắc số này phải ghi rõ là số mẫu.
- `fallbackReply`: câu trả lời khi kho không có thông tin cho câu hỏi.
- `entries`: mỗi mục có `id` dạng `K-[A-H]NN` (không trùng, chữ cái khớp `group`), `kind` (`ANSWER` hoặc `REFUSAL` cho câu ngoài phạm vi), `status` (`APPROVED` hoặc `DRAFT`), `experimental`, `questions` (câu hỏi mẫu dùng để tìm mục, không phải nội dung trả lời), `answer` (tối đa 1200 ký tự) và `sources`.

Chỉ mục `APPROVED` được nạp; mục `DRAFT` bị bỏ qua. Trạng thái hoặc loại khác, thiếu trường, ID trùng hoặc sai dạng đều bị từ chối.

## Nhóm nội dung

A. Giới thiệu và cách dùng trợ lý · B. Đặt xe và giá · C. Giấy phép lái xe · D. Nhận và trả xe · E. Hủy đơn · F. Sau chuyến đi · G. Ngoài phạm vi · H. Chính sách bổ sung.

Các mục `experimental` (hiện chỉ còn chính sách trả xe K-D05) mô tả chính sách đang thử nghiệm, chỉ áp dụng khi cấu hình tương ứng được bật; chatbox mở đầu câu trả lời bằng "Lưu ý: đây là chính sách KDrive đang thử nghiệm.". Từ phiên bản `2026-12-03-v6` (chủ dự án 03/12/2026), cọc chuyển khoản QR là kênh thật: K-B07 (cọc giữ chỗ), K-E02 (hoàn khi hủy) và K-H06 bỏ "thử nghiệm, không thu tiền thật" và không còn `experimental`; trường `answerChanges` ghi các mục đổi để bộ đánh giá viết cho phiên bản cũ vẫn áp dụng (bộ đánh giá chỉ kỳ vọng theo trích dẫn, facts lấy từ bản hiện hành). Phiên bản `2026-12-04-v7` (chủ dự án duyệt 04/12/2026) thêm K-F04: xe gặp sự cố kỹ thuật không do lỗi khách thì KDrive hỗ trợ, khách báo ngay và không tự sửa, chỉ chịu phần thiệt hại do lỗi của mình mà bảo hiểm/bên khác không chi trả; theo đúng lời hợp đồng mẫu, không hứa cứu hộ, đổi xe hay hoàn tiền (hỏi chi nhánh). Mục mới không đổi câu trả lời cũ nên không ghi vào `answerChanges`. Phiên bản `2026-12-04-v8` (chủ dự án 04/12/2026) đổi K-A02 theo hạn mức mới 10 câu hỏi mỗi ngày (trước là 6) và ghi K-A02 vào `answerChanges`. Phiên bản `2026-12-07-v9` (chủ dự án duyệt 07/12/2026) chỉ thêm 12 câu hỏi mẫu cho K-A04, K-B01, K-C01, K-C03, K-D05, K-F01 và K-H01 theo cách khách thường viết; không đổi câu trả lời nào. Phiên bản `2026-12-11-v10` (chủ dự án duyệt 11/12/2026) đổi K-E02 theo chính sách cọc của đơn mới trong [cọc giữ chỗ](booking-deposit.md#hủy-và-hoàn): hủy trước 24 giờ, hủy sát giờ qua nhân viên hoặc KDrive không giao được xe thì hoàn toàn bộ cọc; không đến nhận và không báo trước khi hết ngày nhận thì không hoàn phần cọc đã áp dụng; đơn cũ theo quy tắc lưu trên đơn. K-E02 được ghi vào `answerChanges`. Nhóm H là chính sách mô tả; hệ thống chưa tự kiểm tra hoặc tính tiền các nội dung này. Giá, phí tuyến và danh sách chi nhánh không được ghi cứng trong kho. Câu hỏi đáp không nêu các con số này; chỉ thẻ xe ở lượt tìm xe có tổng tiền, do backend tính tại thời điểm hỏi.

## Sửa kho

Sửa nội dung cần được chủ dự án duyệt trước khi đặt `APPROVED`. Đổi nội dung phải tăng `version`. Hotline trong kho cần khớp cấu hình `AI_HOTLINE`/`AI_HOTLINE_SAMPLE` của [hạn mức câu hỏi](ai-assistant.md#hạn-mức-câu-hỏi-ai-mỗi-ngày).

## Chọn đoạn liên quan

Trước khi gọi model, backend chọn tối đa 4 mục `ANSWER` liên quan đến câu hỏi theo cách xác định, không dùng model: chuẩn hóa tiếng Việt (bỏ dấu, chữ thường), quy một số cụm cùng nghĩa về một dạng ở cả câu hỏi mẫu và câu của khách (ví dụ “bằng lái”, “giấy phép lái xe” → GPLX; “bằng hạng” → GPLX hạng (“hạng” đứng riêng như “xe hạng sang” không đổi); “hình ảnh”, “hình GPLX”, “hình bằng lái”, “chụp hình” → ảnh (“hình” đứng riêng như “hình thức”, “địa hình” không đổi); “trò chuyện” → chat; “cây số” → km; “review”, “nhận xét” → đánh giá; “trực tuyến”, “qua mạng” → online; từ 07/12/2026: “lấy xe” → nhận xe, “bớt tiền” → giảm tiền, “về sớm” → trả sớm, “còn/hết hạn” → còn/hết hiệu lực, “bản chính” → bản gốc, “tải lên” → gửi; “lấy” hay “bớt” đứng riêng không đổi), so khớp âm tiết và cặp âm tiết với câu hỏi mẫu của từng mục, có trọng số theo độ hiếm. Câu không đủ liên quan không nhận đoạn nào; model khi đó chỉ được dùng câu trả lời mặc định hoặc câu từ chối. Các câu từ chối nhóm G luôn là quy tắc cố định trong hướng dẫn cho model, không phải đoạn được chọn.

Hướng dẫn cho model gồm quy tắc, các đoạn kèm ID và phiên bản kho; tin nhắn của khách luôn ở vai người dùng, không ghép vào hướng dẫn. Không gửi tài khoản, token hay ID người dùng. Câu hỏi hiện tại 1–500 ký tự và bị từ chối nếu có email, số điện thoại hoặc số giấy tờ; lịch sử chỉ giữ 6 lượt gần nhất, tối đa 2000 ký tự, bỏ lượt có các dữ liệu này, lượt của khách dài quá 500 ký tự và lượt của trợ lý dài quá 1000 ký tự.

Phiên bản `2026-12-12-v11` thêm K-D07 (hướng dẫn xem điểm trong danh mục gần tuyến) và K-D08 (chưa có dữ liệu trạm xăng/trạm sạc, xem ứng dụng bản đồ). Không đổi câu trả lời cũ nên không thêm `answerChanges`.

Phiên bản `2026-12-14-v12` (`answerChanges`: K-D07) bỏ câu “trợ lý chat chưa tự liệt kê các điểm này” vì chat đã liệt kê điểm gần tuyến cho khách đã đăng nhập (P7b); K-D07 giờ chỉ thêm rằng khách đã đăng nhập có thể hỏi chat theo dạng “từ chi nhánh nhận đến chi nhánh trả có chỗ nào tham quan”, không nêu tên địa điểm.

Phiên bản `2026-12-21-v13` (`answerChanges`: K-C05, K-D07, K-D09, K-H05; 43 mục) cập nhật theo nghiệp vụ Đợt 1–4 sau bảo vệ, đã đối chiếu với source: K-D07 chỉ tới tab "Lộ trình chuyến đi" của đơn thuê và nút "Gợi ý lộ trình cho chuyến thuê" (NV4); K-H05 thêm điều kiện đăng kiểm và bảo hiểm bắt buộc còn hiệu lực đến hết ngày trả đã đặt (NV7); K-D09 mới về xe thay thế khi xe của đơn đang bảo trì: giá và cọc giữ nguyên, khách đồng ý trước hạn đề xuất, hợp đồng phát hành lại; không đổi được thì nhân viên liên hệ và hủy do phía KDrive, hoàn toàn bộ cọc đã ghi nhận (NV5c); K-C05 mới về hồ sơ: email không đổi, đổi số điện thoại cần mật khẩu hiện tại, khóa đổi họ tên khi còn đơn chưa kết thúc (NV2). Câu hỏi mẫu của K-D09 tránh cụm "đổi xe" để không lẫn với "đổi xe giữa chuyến" (chưa hỗ trợ). Không gọi mô hình hay chạy bộ đánh giá cho thay đổi này.
