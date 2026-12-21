# Bộ dữ liệu P8 v1 (nay là bộ regression)

> 13/12/2026: bộ này đã được chấm một lần rồi dùng để chỉnh luật (P8-RULES), nên không còn là held-out. Số đo độc lập
> sau khi chỉnh luật nằm ở [chat-p8-v2](../chat-p8-v2/README.md).

[heldout-input.csv](heldout-input.csv) gồm 135 tin nhắn tiếng Việt để đánh giá việc nhận diện mong muốn chất lượng xe trong chat KDrive. Nhãn đích chỉ gồm **Tiết kiệm nhiên liệu**, **Ghế êm, rộng**, **Cốp rộng**; cột `tu_choi` ghi nhãn bị khách từ chối, `ngoai_nhan` đánh dấu mong muốn chất lượng ngoài ba nhãn.

Các câu được viết riêng từ đặc tả nghiệp vụ và cách khách Việt giao tiếp, không tham khảo mã xử lý, test chất lượng hay kết quả chấm. Có câu không dấu, viết tắt, lỗi gõ, khẩu ngữ Bắc/Trung/Nam, so sánh, phủ định kép và thông tin thuê xe xen kẽ. Nhãn được gán theo ý nghĩa toàn câu; câu hỏi về thuộc tính khi chọn xe được coi là mong muốn. Êm do giảm xóc khác ghế êm; phụ kiện hoặc cơ chế chỉnh ghế/mở cốp không tự mang nhãn về độ êm hay sức chứa. Lời kể quá khứ, câu hỏi định nghĩa và thao tác giao diện không tự thành yêu cầu lọc. Các ca dễ tranh luận có giải thích tại `ghi_chu`.

| Nhóm | Số ca |
| --- | ---: |
| mot_nhan | 45 |
| nhieu_nhan | 20 |
| tu_choi | 15 |
| ngoai_nhan | 20 |
| tron | 20 |
| khong_mong_muon | 15 |

`tron` kết hợp ít nhất hai loại: nhãn muốn, nhãn từ chối, mong muốn ngoài nhãn. Tìm xe theo ngày, chi nhánh, giá, số chỗ hoặc hộp số đơn thuần được xếp `khong_mong_muon`. CSV dùng UTF-8 không BOM, xuống dòng LF, dấu phẩy phân cột; các ô có dấu phẩy được bọc ngoặc kép và nhiều nhãn ngăn bằng `|`.

Giới hạn: đây là dữ liệu tổng hợp một lượt chat, không đại diện tần suất khách thật hoặc hội thoại nhiều lượt. Cách hiểu các ca nhập nhằng là quy ước gán nhãn của bộ dữ liệu, cần đọc cùng ghi chú. Nhãn sức chứa/độ thoải mái chỉ là mong muốn định tính, không xác nhận xe thực tế chứa vừa hành lý hay đáp ứng sức khỏe. Dữ liệu không chứng minh hệ thống lọc đúng, xử lý hội thoại đúng hoặc đã đạt nghiệm thu; không đổi nhãn theo kết quả bộ chấm để tăng điểm.

## Chấm

Bộ chấm: `backend/src/test/java/com/carrental/modules/ai/chat/ChatQualityWishesHeldoutTest.java`, đọc CSV, chạy bộ luật
đọc mong muốn của chat trên từng câu và ghi `backend/target/p8-heldout/report.md` (tỉ lệ đúng, độ chính xác/độ phủ từng
nhãn, danh sách ca sai). Test kiểm định dạng và khóa SHA-256 của CSV; điểm số chỉ được đo, không dùng làm ngưỡng đạt.

```
cd backend
./mvnw -o -B -ntp test -Dtest=ChatQualityWishesHeldoutTest
```

Báo cáo: `backend/target/p8-heldout/report-chat-p8.md`.

Lần chấm đầu (13/12/2026, HEAD ffa85d57): đúng cả ba phần 41/135 (30,4%); nhãn muốn 67/135; nhãn từ chối 110/135;
nhận ra mong muốn ngoài nhãn 113/135.

Sau khi chỉnh luật (P8-RULES, 13/12/2026): 134/135 trên bộ này. Con số này không độc lập vì luật được chỉnh theo chính bộ này.
