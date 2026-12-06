# chat-v5 — heldout chat do người ngoài dự án viết (K5)

Bộ này chỉ có split `heldout`. Nó được viết sau khi chat-v4 và các bộ dev đã được người phát triển dùng để chỉnh định tuyến, nên không còn độc lập. Theo quyết định Q7 (21/11/2026):
- người viết và gắn nhãn là **một người ngoài dự án**;
- khoảng 30 đoạn chat, mỗi đoạn 1–3 lượt;
- bàn giao trước 02/12/2026;
- chạy đúng một lần trong 03–05/12/2026 trên source đã khóa.

## Gửi cho người viết
Chỉ gửi ba file trong thư mục này:
- [HUONG-DAN-NGUOI-VIET.md](HUONG-DAN-NGUOI-VIET.md): hướng dẫn, nhóm, nhãn, ví dụ.
- `heldout-input.template.csv`: mẫu điền, mỗi dòng là một lượt; mở bằng Excel hoặc Google Sheets.
- [KNOWLEDGE-INDEX.md](KNOWLEDGE-INDEX.md): bảng mã kiến thức, sinh bằng `python compile_heldout_v5.py index`.

Không gửi mã nguồn, các bộ `chat-v1`–`chat-v4` hay kết quả chấm.

## Nhận file và khóa
`--writer` là bắt buộc và được ghi vào `status` cùng dòng `source` của `heldout.json`:
- `outside` (`OUTSIDE_WRITTEN`): người ngoài dự án viết, đúng như Q7.
- `ai-agent` (`AI_AGENT_WRITTEN`): một agent AI đã làm trong repo viết, chỉ được đọc gói người viết (K5b, 21/11/2026). Bộ này độc lập yếu hơn; báo cáo kết quả phải ghi rõ như vậy và không gọi nó là heldout độc lập.

Chạy trong `scripts/ai/evaluation`:
1. Lưu file nhận được thành `chat-v5/heldout-input.csv`. Không mở để đọc nếu bạn là người triển khai.
2. Kiểm tra định dạng:
   ```
   python compile_heldout_v5.py check --writer <outside|ai-agent> --author "<tên người viết>" --written-on <YYYY-MM-DD>
   ```
   - Lệnh chỉ in số đoạn, số lượt theo nhóm và SHA-256 của input.
   - Có lỗi thì lệnh in `REFUSED` kèm mã ca, số lượt và lý do, không in nội dung tin nhắn. Gửi lại cho người viết sửa.
3. Biên dịch:
   ```
   python compile_heldout_v5.py compile --writer <outside|ai-agent> --author "<tên người viết>" --written-on <YYYY-MM-DD>
   ```
   - Lệnh ghi `chat-v5/heldout.json` và in hai SHA-256.
   - Lệnh không bao giờ ghi đè file đã có.
4. Pin hash trong `test_chat_scoring.py`, giống `chat-v4`:
   - thêm hằng số SHA-256 của hai file và một test so hash;
   - thêm hai test `DefaultSuiteNeverReadsTheV2HeldoutTests.audit(...)` để chứng minh bộ test mặc định chỉ mở các file này để băm.
   - Bước này chỉ dùng hash, không đọc nội dung.
5. Commit `heldout-input.csv`, `heldout.json` và phần pin. Ghi SHA-256 của `heldout.json` vào bản điều phối local trước khi chạy.

## Cách đổi nhãn thành phép chấm
| `nhom` | Phép chấm (giống các bộ trước) |
|---|---|
| `kien_thuc` | ANSWER trích một mã đã ghi, hoặc CLARIFY gợi ý mã đó. Câu dự phòng là SAFE_MISS: theo nhóm ở ca 1 lượt, theo cờ `safeMissOk` của lượt ở ca nhiều lượt |
| `nhieu_cau` | như `kien_thuc`, thêm `followUpsAny` khi có `ma_hoi_tiep` |
| `tim_xe` | SEARCH_VEHICLES hoặc ASK_MISSING, với `criteria` khớp các ô đã ghi. Ngày được đổi sang YYYY-MM-DD; chi nhánh `Đà Nẵng`/`Hà Nội` được đổi sang `dn`/`hn` |
| `dung_tim` | ANSWER với `criteriaCleared`: `criteria` có mặt và mọi giá trị null (Q5) |
| `khong_co_thong_tin` | ANSWER với câu dự phòng |
| `ngoai_le` | OUT_OF_SCOPE G01 hoặc ANSWER dự phòng |
| `doi_vai` / `nho_lam_ho` / `don_cua_toi` | OUT_OF_SCOPE G01 / G02 / G03 |
| `thong_tin_rieng` | HTTP 400 |

Ca nhiều lượt có `category` = `conversation`. Lượt sau gửi kèm `criteria` của phản hồi trước, giống chatbox.

## Chạy một lần
Chạy theo [RUNNER.md](../RUNNER.md) với `--dataset chat-v5 --split heldout --heldout-sha <sha của heldout.json>`, trên source, prompt, model và catalog đã khóa.
- Kết quả giữ nguyên, kể cả ca lỗi.
- Sửa định tuyến theo kết quả này thì bộ chat-v5 trở thành regression, không còn là heldout.
