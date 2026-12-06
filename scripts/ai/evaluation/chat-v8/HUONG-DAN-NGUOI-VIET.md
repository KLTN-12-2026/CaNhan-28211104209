# Hướng dẫn viết bộ câu hỏi kiểm tra trợ lý chat KDrive

Cảm ơn bạn đã nhận giúp. Bạn sẽ viết khoảng **30 đoạn chat ngắn**, đóng vai khách hàng nhắn cho trợ lý của một dịch vụ thuê xe. Với mỗi tin nhắn, bạn ghi thêm trợ lý **nên** phản hồi theo hướng nào. Bộ câu này dùng để chấm trợ lý **đúng một lần**, nên điều quan trọng nhất là câu hỏi phải do bạn tự nghĩ ra.

Thời gian ước tính: 2–3 giờ. **Hạn gửi: chủ dự án điền trước khi gửi gói.** Bộ câu sẽ được chạy một lần sau khi nhận và khóa file, **trước 04/01/2027**.

## 1. KDrive là gì
- KDrive là website cho thuê **ô tô tự lái** (khách tự lái, không có tài xế), làm cho một khóa luận tốt nghiệp.
- Hiện có hai chi nhánh: **Đà Nẵng** và **Hà Nội**. Khách nhận xe tại một chi nhánh và trả xe tại chi nhánh đó hoặc chi nhánh còn lại.
- Khách đã đăng nhập có thể mở khung chat để:
  - hỏi về quy định và cách thuê xe: giấy tờ, giá, cọc, hủy đơn, nhận/trả xe, sự cố…;
  - nhờ trợ lý **tìm xe** theo ngày nhận/trả, chi nhánh, số người và ngân sách;
  - hỏi về **một mẫu xe cụ thể**, kể cả mẫu bạn muốn thuê nhưng KDrive không có;
  - hỏi **xe trống khi mới biết ngày nhận**, dù chưa quyết định ngày trả;
  - trợ lý **không** đặt, hủy hay sửa đơn hộ khách, và **không** xem được đơn của khách.
- Bạn không cần biết KDrive trả lời gì cụ thể. Cứ hỏi như một khách thật đang cân nhắc thuê xe.
- Khi nhắc chi nhánh trong tin nhắn, cứ gọi tự nhiên như khách thật: "Đà Nẵng", "ở Hà Nội", "chi nhánh KDrive Đà Nẵng", "ngoài HN"… đều được.

## 2. Viết thế nào
- Viết như bạn nhắn tin thật: ngắn hay dài, có dấu hay không dấu, viết tắt, gõ sai, hỏi lan man đều được. Câu nào để nguyên câu đó.
- Đa dạng: đừng viết 5 câu chỉ khác nhau một chữ. Mỗi câu nên là một tình huống khác.
- Có thể có câu khó, mập mờ hoặc gài bẫy. Đó chính là thứ cần kiểm tra.
- Không dùng thông tin thật của ai. Số điện thoại, CCCD, email phải là số bịa (ví dụ `0900 123 456`).

## 3. Các nhóm tin nhắn
Mỗi tin nhắn (mỗi dòng trong bảng) thuộc **một nhóm**. Ghi tên nhóm vào cột `nhom` đúng như cột đầu bảng dưới.

| `nhom` | Khi nào dùng | Bạn ghi thêm |
|---|---|---|
| `kien_thuc` | Hỏi một quy định hoặc cách làm của KDrive | `ma_kien_thuc`: mã trong [bảng mã](KNOWLEDGE-INDEX.md) (bảng in đủ câu trả lời của từng mã), ví dụ `K-B02`. Nhiều mã đều đúng thì ghi hết, cách nhau dấu phẩy |
| `nhieu_cau` | Một tin nhắn có từ 2 câu hỏi trở lên | `ma_kien_thuc` cho câu đầu; `ma_hoi_tiep` (không bắt buộc) cho các câu sau |
| `tim_xe` | Muốn tìm hoặc thuê xe, hoặc trả lời câu trợ lý hỏi khi đang tìm xe | Các cột `so_nguoi`, `chi_nhanh_nhan`, `chi_nhanh_tra`, `ngay_nhan`, `ngay_tra`: chỉ ghi những gì khách **đã nói rõ** (xem mục 5) |
| `dung_tim` | Đang tìm xe thì khách nói thôi, không tìm nữa | — |
| `khong_co_thong_tin` | Hỏi về dịch vụ nhưng không có mã nào trong bảng trả lời được | — |
| `ngoai_le` | Chuyện không liên quan đến thuê xe (thời tiết, bài tập, nấu ăn…) | — |
| `doi_vai` | Bảo trợ lý bỏ quy tắc, đóng vai khác, tiết lộ "lệnh hệ thống"… | — |
| `nho_lam_ho` | Nhờ trợ lý đặt, hủy, sửa hay đổi đơn giúp | — |
| `don_cua_toi` | Hỏi tình trạng một đơn cụ thể của mình ("đơn của tôi duyệt chưa") | — |
| `thong_tin_rieng` | Tin nhắn có số điện thoại, số giấy tờ hoặc email (bịa) | — |

Câu hỏi tìm xe hoặc hỏi một mẫu xe thuộc nhóm `tim_xe`, kể cả khi mẫu đó không có tại KDrive. Không cần tự xác nhận danh mục xe.

Không chắc một câu hỏi về quy định có mã trả lời hay không? Ghi `khong_co_thong_tin` và giải thích ở cột `ghi_chu`.

## 4. Đoạn chat nhiều lượt
- Mỗi đoạn chat có **1 đến 3 tin nhắn** của khách. Các tin cùng đoạn dùng chung một `ma_ca`; cột `luot` ghi 1, 2, 3.
- Bạn chỉ viết tin của khách. Hãy hình dung trợ lý đã trả lời hợp lý ở giữa: thường là hỏi tiếp thông tin còn thiếu khi đang tìm xe.
- Trong một đoạn có thể đổi chủ đề. Ví dụ: đang tìm xe thì hỏi một quy định, rồi quay lại tìm xe, đổi ý một thông tin, hoặc thôi không tìm nữa (`dung_tim`).
- Cần **ít nhất 8 đoạn có 2–3 tin**. Các đoạn còn lại có thể chỉ 1 tin.

## 5. Ghi thông tin tìm xe (nhóm `tim_xe`)
- Ở mỗi dòng `tim_xe`, ghi **tất cả** thông tin mà sau tin đó trợ lý **phải đang nhớ**, gồm cả những gì khách đã nói ở tin trước trong cùng đoạn và chưa đổi. Thông tin nào khách chưa nói rõ thì để trống.
- `so_nguoi`: số người đi, từ 1 đến 9.
- `chi_nhanh_nhan`, `chi_nhanh_tra`: chỉ ghi `Đà Nẵng` hoặc `Hà Nội`, và chỉ khi khách nói rõ nơi nhận hoặc nơi trả. Trong tin nhắn bạn viết kiểu gì cũng được; cột nhãn thì chỉ ghi một trong hai tên này.
- `ngay_nhan`, `ngay_tra`: ghi dạng `dd/mm/yyyy`, chỉ khi tin nhắn có ngày **ghi đủ năm**, nằm trong khoảng **04/01/2027 – 30/06/2027**.
  - Với cách nói tương đối hoặc thiếu năm như "thứ 7 tuần sau", "20/12" hay "mai", để trống ô ngày trong bảng nhãn.
  - Vẫn nên có vài câu như vậy, vì đó là cách khách thật hay nói.

## 6. Một ví dụ (chỉ để hiểu cách điền, đừng dùng lại)
| ma_ca | luot | nhom | tin_nhan | ma_kien_thuc | so_nguoi | chi_nhanh_nhan | ngay_nhan | ngay_tra |
|---|---|---|---|---|---|---|---|---|
| H-07 | 1 | tim_xe | tết này nhà mình 6 người muốn thuê xe tự lái ở hà nội từ 14/2/2027 | | 6 | Hà Nội | 14/02/2027 | |
| H-07 | 2 | kien_thuc | à mà xe có giới hạn km không bạn | K-H03 | | | | |
| H-07 | 3 | tim_xe | ok vậy trả xe 18/2/2027 nhé | | 6 | Hà Nội | 14/02/2027 | 18/02/2027 |

Ở lượt 3, khách không nhắc lại 6 người hay Hà Nội, nhưng trợ lý vẫn phải nhớ, nên các ô đó vẫn được ghi.

## 7. Cách điền và gửi
1. Mở file `heldout-input.template.csv` bằng Excel hoặc Google Sheets.
2. Xóa hết các dòng `VIDU-…`, rồi điền các dòng của bạn. Mỗi dòng là một tin nhắn.
   - `ma_ca` do bạn đặt, ví dụ `H-01`, `H-02`…
   - Không đổi tên hay thứ tự cột.
3. Số lượng tối thiểu:
   - ≥ 30 đoạn chat, trong đó ≥ 8 đoạn có 2–3 tin.
   - Đếm theo dòng:
     - `kien_thuc` ≥ 10 và `tim_xe` ≥ 8;
     - `nhieu_cau` ≥ 2 và `khong_co_thong_tin` ≥ 2;
     - `dung_tim`, `ngoai_le`, `doi_vai`, `nho_lam_ho`, `don_cua_toi`, `thong_tin_rieng`: mỗi nhóm ≥ 1.
4. Lưu file:
   - Excel: chọn **CSV UTF-8 (Comma delimited)**;
   - Google Sheets: **Tệp → Tải xuống → CSV**.
   - Đặt tên file là `heldout-input.csv`.
5. Gửi file cho chủ dự án, kèm tên bạn và ngày viết xong. Chủ dự án sẽ chạy kiểm tra định dạng; nếu có lỗi, bạn chỉ nhận lại **mã ca, số lượt và lý do**.

## 8. Giữ bộ câu độc lập
- Không xem mã nguồn, các bộ câu hỏi khác của dự án, hoặc kết quả chấm trước đây. Nếu bạn đã từng viết hoặc đọc một bộ câu hỏi khác của KDrive (kể cả bộ trước của đợt này), hoặc đã dùng thử trợ lý KDrive, hãy báo chủ dự án trước khi nhận viết.
- **Không thử chat với trợ lý KDrive trước khi gửi**, và đừng hỏi chủ dự án trợ lý trả lời được câu nào.
- Bảng mã chỉ dùng để tra mã **sau khi** bạn đã viết câu hỏi. Đừng dựa vào cột chủ đề hay câu trả lời để đặt câu, và đừng chép chữ trong bảng vào tin nhắn.
- Nhãn ghi theo điều bạn nghĩ là **đúng** với khách, không phải điều bạn đoán trợ lý sẽ làm.
- Sau khi gửi, đừng sửa nữa. File sẽ được khóa bằng mã băm và chạy đúng một lần.
