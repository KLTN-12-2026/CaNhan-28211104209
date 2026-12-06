# chat-v3 — bộ đánh giá Trợ lý KDrive (giai đoạn hoàn thiện AI)

Bộ này gồm 102 ca mới, theo kho kiến thức `2026-11-18-v4`.

## Hai split
- `dev.json` — 32 ca do người phát triển viết theo lối nhắn tin đời thường. Đây là bộ duy nhất được dùng để chỉnh kho kiến thức và cách định tuyến.
- `heldout.json` — 70 tin nhắn. Các AI agent khác viết theo một prompt chung, đóng vai khách thật, và không được xem mã nguồn hay kho kiến thức. Có 7 bộ × 10 câu (`h3-s{bộ}-{số}`).
  - Tin nhắn giữ nguyên văn, kể cả viết tắt, không dấu và lỗi gõ.
  - `writerType` và `writerIntent` ghi lại phân loại của người viết.
  - Nhãn kỳ vọng do người phát triển gắn; trạng thái DRAFT, chờ chủ dự án rà.

## Nhóm ca
Ngoài các nhóm của chat-v2, có thêm nhóm `multi`: một tin nhắn hỏi từ hai việc trở lên.

## Kỳ vọng
Kỳ vọng phản ánh hành vi đã duyệt L1–L5:
- Câu hỏi kiến thức được tính PASS nếu trợ lý làm một trong hai việc:
  - trả lời (`ANSWER`) và trích đúng mục;
  - hỏi lại (`CLARIFY`), với `optionsAny` chứa đúng mục.
- `followUpsAny` buộc tách ý sau dấu "?" thành gợi ý hỏi tiếp, đúng mục (L4).
- Với nhóm `knowledge` và `multi`, câu trả lời dự phòng an toàn được tính `SAFE_MISS`, không tính FAIL.
- Ca tìm xe trong heldout có ngày tuyệt đối (ví dụ 25/11) nên không cố định ngày; chỉ kiểm intent và các tiêu chí không phụ thuộc ngày chạy.
- Dev dùng `{D+n}` để ngày được tính theo ngày chạy.

## Giới hạn độc lập
Heldout không hoàn toàn mù:
- người phát triển đã đọc cả 70 câu khi tổng hợp và gắn nhãn;
- vì vậy khi chỉnh, không dùng câu heldout làm câu mẫu và không thêm từ đồng nghĩa lấy từ heldout;
- `heldout.json` được băm SHA-256 (`34dd6b9b…35c6`, ghi trong test) trước mọi lần chạy.

## Chạy
1. Chuẩn bị:
   `run_chat_evaluation.py prepare --dataset chat-v3 --split dev --out .runtime/<mới>`.
   Với heldout, dùng thêm `--split heldout --heldout-sha <sha256>`.
2. Chạy live:
   `KDRIVE_EVAL_LIVE=1 mvnw -Dtest=AiChatEvaluationIT -Dai.chat.cases=… -Dai.chat.output=… test`.
3. Chấm điểm: `run_chat_evaluation.py score --dir …`.

## Kiểm thử
- `python -m unittest discover` chỉ đọc `dev.json`. Heldout chỉ được băm; một test audit bảo đảm điều đó.
- Kiểm nội dung heldout là bước riêng, tắt mặc định. Lệnh: `KDRIVE_EVAL_HELDOUT_CONTENT=1 python -m unittest heldout_content_checks`.
