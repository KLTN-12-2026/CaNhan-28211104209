# Bộ held-out chat v9

- `heldout-input.csv`: 245 tin nhắn, 223 đoạn chat (17 đoạn nhiều lượt), gộp từ ba bộ do ba người viết độc lập theo
  prompt v9 (mã ca `V9-G-…`, `V9-K-…`, `V9-R-…`). Cột giống `chat-v8/heldout-input.template.csv`; mã kiến thức theo
  `chat-v8/KNOWLEDGE-INDEX.md` (2026-12-07-v9).
- Xử lý trước khi khóa (08/12/2026):
  - căn lại 60 dòng bị lệch cột trong file gốc theo nội dung từng ô (mã K-, số người, tên chi nhánh, ngày dd/mm/yyyy,
    phần còn lại vào `ghi_chu`); sửa 2 dòng 12 cột đặt nhầm ô (`V9-K-30` lượt 1, `V9-R-40`);
  - đổi tiền tố một bộ sang `V9-R-` để không trùng mã ca;
  - bỏ 2 dòng trùng nguyên văn với một lượt trong đoạn nhiều lượt ("Hà Nội", "4 người"); câu cùng nghĩa nhưng khác
    cách diễn đạt được giữ.
- Bỏ thêm 10 dòng (8 ca) không dùng được khi nhập vào hệ thống: câu dừng tìm khi chưa có cuộc tìm xe nào
  (`V9-G-56`, `V9-G-57`, `V9-R-78`), mảnh trả lời không có ngữ cảnh (`V9-G-88`, `V9-R-38`, cả ca `V9-K-34`) và câu mô tả
  kịch bản thay vì lời khách (`V9-R-83`, `V9-R-84`).
- Ngân sách/hộp số (nếu có) nằm trong `ghi_chu` dạng `ngan_sach=…`, `hop_so=…`.
- Sửa định dạng khi biên dịch (08/12/2026, không đổi lời nhắn):
  - 10 dòng lượt 2–3 bị đặt mã ca riêng được gộp vào ca mở đầu ngay trước (`V9-G-36`→`35`, `38`→`37`, `40`→`39`,
    `42`→`41`, `44`→`43`, `46`→`45`, `50`→`49`, `52` và `53`→`51`, `55`→`54`);
  - 5 dòng `kien_thuc` có `ma_hoi_tiep` chuyển sang `nhieu_cau`;
  - `V9-G-05`, `V9-G-85` (`nhieu_cau`) và ngày của `V9-G-82` (ngày trả trước ngày nhận) chuyển vào `ghi_chu`,
    vì định dạng không chấm các cột đó ở nhóm này hoặc không nhận khoảng ngày ngược.
- Biên dịch: `python -X utf8 compile_heldout_v9.py compile --writer ai-agent ...` → `heldout.json`: 213 ca, 26 hội thoại.
  Hai file được khóa bằng SHA-256 trong `test_chat_scoring.py` (`ChatV9HeldoutTests`).
- Chạy: `run_chat_evaluation.py prepare --dataset chat-v9 --split heldout`, `run_chat_live.py --provider gemini
  --branch-names website --max-gemini-requests N --budget-purpose <mã>` (hai cờ cuối bắt buộc từ 15/12/2026), rồi `run_chat_evaluation.py score`. Nhãn tìm xe không chấm ngân sách/hộp số.
