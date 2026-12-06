# chat-v7 — heldout chat mới cho đánh giá độc lập (mục 4 kế hoạch 04/12/2026)

chat-v6 đã chạy một lần ngày 04/12/2026, và các sửa đổi sau đó được làm khi đã biết kết quả của nó, nên chat-v6 nay là bộ regression. chat-v7 là bộ độc lập kế tiếp. Bộ này chỉ có split `heldout`.

**Trạng thái (04/12/2026):** chủ dự án chọn để agent viết; Codex viết, chỉ đọc ba file của gói; chủ dự án giữ nguyên bản nháp. Đã biên dịch `--writer ai-agent` (AI_AGENT_WRITTEN), 32 đoạn, 8 hội thoại; `heldout.json` và `heldout-input.csv` được khóa bằng SHA-256 trong `test_chat_scoring.py`. Báo cáo phải ghi bộ này do AI viết, không phải người ngoài dự án.

- Người viết và gắn nhãn: **một người ngoài dự án** do chủ dự án bố trí (`--writer outside`, `OUTSIDE_WRITTEN`), chưa từng đọc bộ câu hỏi nào khác của KDrive và chưa dùng thử trợ lý. Nếu chủ dự án quyết định khác (ví dụ agent viết), biên dịch bằng `--writer ai-agent` và báo cáo ghi đúng nguồn.
- Khoảng 30 đoạn chat, mỗi đoạn 1–3 lượt; nhóm, nhãn và số lượng tối thiểu giống chat-v5/v6.
- Khác chat-v6: ngày trong nhãn nằm trong **04/01/2027 – 30/06/2027**, để bộ chạy vào bất kỳ ngày nào trong tháng 12/2026 cũng không hỏi ngày nhận đã qua. Vì vậy phải chạy **trước 04/01/2027**.
- Bảng mã [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md) in đủ câu trả lời, sinh từ kho hiện hành bằng `python compile_heldout_v7.py index`. Nếu kho kiến thức đổi trước khi gửi gói, sinh lại bảng (test kiểm bảng khớp kho).

## Gửi cho người viết
Điền hạn gửi vào dòng "Hạn gửi" trong hướng dẫn, rồi chỉ gửi ba file:
- [HUONG-DAN-NGUOI-VIET.md](HUONG-DAN-NGUOI-VIET.md)
- `heldout-input.template.csv`
- [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md)

Không gửi mã nguồn, các bộ `chat-v1`–`chat-v6` hay kết quả chấm.

## Nhận file, khóa, chạy một lần
Giống [chat-v6/README.md](../chat-v6/README.md), thay `v6` bằng `v7`:
1. Lưu file nhận được thành `chat-v7/heldout-input.csv`. Người triển khai không mở để đọc.
2. `python compile_heldout_v7.py check --writer outside --author "<tên>" --written-on <YYYY-MM-DD>`: chỉ in số đếm, SHA-256 hoặc `REFUSED` kèm mã ca, lượt, lý do.
3. `python compile_heldout_v7.py compile ...`: ghi `chat-v7/heldout.json`, không bao giờ ghi đè.
4. Pin SHA-256 của hai file trong `test_chat_scoring.py` (như chat-v6) và thêm hai test audit.
5. Khóa trước khi chạy: commit hai file và phần pin; ghi vào bản điều phối local SHA commit source, phiên bản kho kiến thức, model/provider và cấu hình chạy (`python scripts/ai/freeze_pin.py` nếu dùng).
6. Chạy một lần với `-Dai.chat.branchNames=website`, rồi `run_chat_evaluation.py score`.

## Đọc kết quả
- ERROR (provider lỗi, kể cả bước xác nhận lần hai không khả dụng `CONFIRM_UNAVAILABLE`) báo riêng, không tính vào chất lượng.
- Kết quả giữ nguyên, kể cả ca lỗi; không chạy lại để lấy điểm đẹp hơn.
- Không so điểm chat-v7 với chat-v6 như "mức cải thiện": hai bộ đề khác nhau.
- Sửa định tuyến hoặc kho theo kết quả này thì chat-v7 trở thành regression.
