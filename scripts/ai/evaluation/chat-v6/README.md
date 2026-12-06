# chat-v6 — heldout chat do người ngoài dự án viết (V6)

Bộ này chỉ có split `heldout`. Các bộ trước (`chat-v1`–`chat-v5`) đã được người phát triển xem hoặc dùng để chỉnh định tuyến, nên không còn độc lập. Theo quyết định của chủ dự án ngày 22/11/2026:
- người viết và gắn nhãn là **một người ngoài dự án** (`--writer outside`, `OUTSIDE_WRITTEN`), chưa từng đọc bộ câu hỏi nào khác của KDrive;
- khoảng 30 đoạn chat, mỗi đoạn 1–3 lượt; nhóm, nhãn và số lượng tối thiểu giống chat-v5;
- người viết gửi file **trước 03/12/2026**;
- kiểm định dạng, biên dịch, pin hash và khóa source, rồi chạy **đúng một lần trong 04–06/12/2026**.

Khác chat-v5:
- bảng mã [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md) in **đủ câu trả lời** của từng mã, không cắt ở 90 ký tự, để người viết chọn đúng mã;
- lúc chạy, hai chi nhánh trong H2 mang tên giống website (`-Dai.chat.branchNames=website`, xem dưới).

## Gửi cho người viết
Chỉ gửi ba file trong thư mục này:
- [HUONG-DAN-NGUOI-VIET.md](HUONG-DAN-NGUOI-VIET.md): hướng dẫn, nhóm, nhãn, ví dụ.
- `heldout-input.template.csv`: mẫu điền, mỗi dòng là một lượt; mở bằng Excel hoặc Google Sheets.
- [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md): bảng mã kiến thức, sinh bằng `python compile_heldout_v6.py index`.

Không gửi mã nguồn, các bộ `chat-v1`–`chat-v5` hay kết quả chấm.

## Nhận file và khóa
Chạy trong `scripts/ai/evaluation`:
1. Lưu file nhận được thành `chat-v6/heldout-input.csv`. Không mở để đọc nếu bạn là người triển khai.
2. Kiểm tra định dạng:
   ```
   python compile_heldout_v6.py check --writer outside --author "<tên người viết>" --written-on <YYYY-MM-DD>
   ```
   - Lệnh chỉ in số đoạn, số lượt theo nhóm và SHA-256 của input.
   - Có lỗi thì lệnh in `REFUSED` kèm mã ca, số lượt và lý do, không in nội dung tin nhắn. Gửi lại cho người viết sửa.
3. Biên dịch:
   ```
   python compile_heldout_v6.py compile --writer outside --author "<tên người viết>" --written-on <YYYY-MM-DD>
   ```
   - Lệnh ghi `chat-v6/heldout.json` và in hai SHA-256. Lệnh không bao giờ ghi đè file đã có.
4. Pin hash trong `test_chat_scoring.py`, giống `chat-v4`/`chat-v5`: hằng số SHA-256 của hai file, một test so hash và hai test `DefaultSuiteNeverReadsTheV2HeldoutTests.audit(...)`. Bước này chỉ dùng hash.
5. Commit `heldout-input.csv`, `heldout.json` và phần pin; ghi SHA-256 của `heldout.json` và SHA commit source đã khóa vào bản điều phối local trước khi chạy.

Phép chấm từng nhóm giống bảng trong [chat-v5/README.md](../chat-v5/README.md#cách-đổi-nhãn-thành-phép-chấm).

## Chạy một lần (04–06/12/2026)
Giống các bộ trước (xem [chat-v2/README.md](../chat-v2/README.md)), trên source, prompt, model và catalog đã khóa:
1. `python run_chat_evaluation.py prepare --dataset chat-v6 --split heldout --heldout-sha <sha của heldout.json> --out <thư mục mới trong .runtime>`.
2. Trong `backend/`, chạy live **kèm `-Dai.chat.branchNames=website`**:
   ```
   KDRIVE_EVAL_LIVE=1 ./mvnw -o -Dtest=AiChatEvaluationIT -Dsurefire.failIfNoSpecifiedTests=false -Dai.chat.branchNames=website -Dai.chat.cases=<thư mục>/cases.json -Dai.chat.output=<thư mục>/observations.json test
   ```
   Trước khi hỏi, IT đổi tên hai chi nhánh H2 thành "KDrive Đà Nẵng" (`dn`) và "KDrive Hà Nội" (`hn`) như DB website, và ghi `branchNames: website` vào report. Không đổi seed, matcher hay sản phẩm; các bộ dev/probe vẫn chạy với tên fixture.
3. `python run_chat_evaluation.py score --dir <thư mục>`.

- Kết quả giữ nguyên, kể cả ca lỗi.
- Sửa định tuyến theo kết quả này thì chat-v6 trở thành regression, không còn là heldout.
