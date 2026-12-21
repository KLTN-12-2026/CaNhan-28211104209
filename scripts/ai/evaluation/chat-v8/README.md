# chat-v8 — gói viết heldout chat

Gói chuẩn bị bộ câu hỏi mới sau thay đổi về hỏi mẫu xe và xe trống theo ngày nhận. Chỉ có split `heldout`. Chưa chạy đánh giá.

**Trạng thái (05/12/2026):** Codex viết bản nháp chỉ từ ba file của gói (AI_AGENT_WRITTEN); chủ dự án sửa giọng văn và nội dung rồi dán bản cuối vào phiên làm việc của người cài đặt, nên **người cài đặt đã đọc bộ này**: không được chỉnh định tuyến, kho kiến thức, prompt hay bộ chấm theo nó trước lần chạy duy nhất. Đã biên dịch `--writer ai-agent`, 30 đoạn, 8 hội thoại; `heldout.json` và `heldout-input.csv` được khóa bằng SHA-256 trong `test_chat_scoring.py`. Báo cáo phải ghi bộ này do AI viết nháp và chủ dự án chỉnh sửa, không phải người ngoài dự án.

- Ít nhất 30 đoạn, mỗi đoạn 1–3 lượt; tối thiểu 8 hội thoại nhiều lượt. Nhóm và số lượng tối thiểu giữ theo compiler v5/v7.
- Ngày trong nhãn: **04/01/2027 – 30/06/2027**, gồm hai đầu mút. Phải chạy **trước 04/01/2027**. Nếu lịch chạy thay đổi, cần điều chỉnh khoảng ngày trước khi viết và khóa bộ đề.
- Bảng mã sinh từ `backend/src/main/resources/ai/kdrive-knowledge.json`, phiên bản hiện tại `2026-12-04-v8`. Phiên bản kho và tên bộ chat là hai định danh riêng.

## Gửi cho người viết

Chủ dự án điền hạn gửi, rồi chỉ gửi ba file:

- [HUONG-DAN-NGUOI-VIET.md](HUONG-DAN-NGUOI-VIET.md)
- [heldout-input.template.csv](heldout-input.template.csv)
- [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md)

Không gửi source, bộ chat-v1–v7 hoặc kết quả chấm. Người viết tự nghĩ câu hỏi trước rồi tra bảng mã để gắn nhãn. Bảng mã in nguyên câu trả lời để gắn nhãn, không dùng để gợi câu hỏi. Nếu kho đổi trước khi gửi, sinh lại bảng và kiểm tra tính nhất quán.

Ghi đúng nguồn: người ngoài dự án dùng `--writer outside` (`OUTSIDE_WRITTEN`); agent viết dùng `--writer ai-agent` (`AI_AGENT_WRITTEN`). Bộ do agent viết không được báo cáo là do người ngoài dự án viết. Người viết báo việc từng xem bộ cũ hoặc dùng trợ lý để chủ dự án quyết định trước khi viết.

## Nhận file và khóa sau khi duyệt

Các lệnh sau chạy từ `scripts/ai/evaluation/`:

```text
python -X utf8 compile_heldout_v8.py index
python -X utf8 compile_heldout_v8.py check --writer ai-agent --author "<tên>" --written-on <YYYY-MM-DD>
python -X utf8 compile_heldout_v8.py compile --writer ai-agent --author "<tên>" --written-on <YYYY-MM-DD>
```

1. Lưu bài được duyệt thành `chat-v8/heldout-input.csv`; thay mọi dòng `VIDU`. Đổi `--writer` theo đúng nguồn.
2. `check` không ghi file; chỉ in số đếm, hash hoặc mã ca/lượt/lý do từ chối. `compile` ghi `chat-v8/heldout.json` và từ chối ghi đè.
3. Sau khi duyệt, pin SHA-256 hai file và thêm test audit trong `test_chat_scoring.py`. Người điều phối khóa source/dữ liệu trước khi chạy, ghi source SHA, phiên bản kho, model/provider và cấu hình vào điều phối local.
4. Chuẩn bị bằng `run_chat_evaluation.py prepare`, chạy một lần bằng `run_chat_live.py` với **`--branch-names website`** (từ 15/12/2026 bắt buộc thêm `--max-gemini-requests N --budget-purpose <mã>`; runner đặt trước N request trong sổ ngân sách và chặn ở backend) (Maven: `-Dai.chat.branchNames=website`), rồi `run_chat_evaluation.py score`. Nhãn dùng Đà Nẵng/Hà Nội; fixture mặc định không dùng tên website.

Nhãn tìm xe hiện kiểm ý định và thông tin chuyến đã ghi; chúng không tự chứng minh mẫu xe, thẻ xe hoặc lịch trống đúng. Các tình huống mới cần đối chiếu kết quả thực tế khi nghiệm thu. Gói này không mở rộng tiêu chí chấm hoặc khẳng định chất lượng trợ lý.

## Kiểm thử gói offline

Từ thư mục gốc, chạy suite compiler dùng dữ liệu tổng hợp, không mở heldout cũ:

```text
python -X utf8 -m unittest discover -s scripts/ai/evaluation -p "test_compile_heldout_v*.py"
```

Test kiểm bảng mã, khoảng ngày, provenance, chống ghi đè và từ chối template chưa điền. Không gọi model.

Sau khi chạy thực tế, giữ nguyên cả ca lỗi; ERROR do provider hoặc `CONFIRM_UNAVAILABLE` báo riêng. Không chạy lại để chọn điểm tốt, không so điểm hai bộ khác nhau thành mức cải thiện. Nếu dùng kết quả để sửa hệ thống, bộ đã chạy trở thành regression.
