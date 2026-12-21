# Held-out mong muốn chất lượng xe KDrive

Đây là bộ v3 viết độc lập để đo lại luật sau P8-RULES. Bộ gồm 140 tin nhắn tổng hợp bằng tiếng Việt, dùng đánh giá việc chọn ba nhãn tiện nghi, nhận diện từ chối và báo chưa lọc được mong muốn ngoài nhãn.

Viết mới từ đặc tả nghiệp vụ và cách khách nhắn Zalo/Messenger; không tham khảo bộ v1/v2, mã ánh xạ, test quality wish hay bằng chứng runtime. Có cách nói Bắc/Trung/Nam, không dấu, lỗi gõ, viết tắt, tiếng Anh xen kẽ, so sánh xe quen thuộc, hỏi tu từ, lý do hàm ý và nhắc lại yêu cầu. Tên mẫu xe là mốc so sánh chủ quan của khách, không phải khẳng định thông số xe.

| Nhóm | Số ca |
| --- | ---: |
| mot_nhan | 45 |
| nhieu_nhan | 25 |
| tu_choi | 15 |
| ngoai_nhan | 20 |
| tron | 20 |
| khong_mong_muon | 15 |

Mỗi dòng là một tin độc lập. Chỉ suy ra yêu cầu hàm ý khi câu có căn cứ cụ thể; hồi chỉ thiếu nội dung không được bổ sung bằng lịch sử tưởng tượng. Phủ định đặc tính bất lợi hoặc phủ định kép không tự động thành từ chối. Câu hỏi về sức chứa/độ thoải mái được tính là mong muốn; kể chuyện cũ đơn thuần thì không. Nhóm `tron` gồm nhãn muốn kèm ngoài nhãn và/hoặc từ chối. Các lựa chọn có thể tranh luận được giải thích tại `ghi_chu`.

Giới hạn: dữ liệu viết tay, không đại diện tần suất hội thoại thực tế; không kiểm thử trạng thái nhiều lượt hay xác thực tiện nghi từng xe. Không thể bảo đảm không trùng cách diễn đạt với hai bộ trước vì chủ động không xem chúng. Số chỗ, hộp số, ngân sách thuê và thủ tục không tự trở thành mong muốn chất lượng; phụ kiện ghế trẻ em được coi là câu hỏi dịch vụ. Mọi yêu cầu chất lượng ngoài ba nhãn chỉ được đánh dấu hiện diện, không phân loại chi tiết.

Tệp [heldout-input.csv](heldout-input.csv) dùng UTF-8 không BOM, xuống dòng LF, dấu phẩy phân cột và dấu `|` phân tách nhãn; ô có dấu phẩy hoặc dấu ngoặc kép được trích dẫn theo CSV.

## Chấm

Cùng bộ chấm `ChatQualityWishesHeldoutTest`, báo cáo `backend/target/p8-heldout/report-chat-p8-v3.md`. CSV khóa SHA-256
trước lần chấm đầu; không chỉnh luật theo bộ này.

| Luật | Đúng cả ba phần | Nhãn muốn | Nhãn từ chối | Ngoài nhãn |
|---|---|---|---|---|
| Trước P8-RULES (HEAD ffa85d57) | 22/140 | 51/140 | - | - |
| Sau P8-RULES (030e5a39) | 46/140 (32,9%) | 66/140 | 119/140 | 117/140 |
| P8-MODEL, chỉ Gemini (210010be) | 132/140 | 135/140 | 138/140 | 136/140 |
| P8-MODEL, kết hợp như backend (210010be) | 130/140 (92,9%) | 133/140 | 138/140 | 136/140 |
| Sau review 13/12, luật | 46/140 (32,9%) | 66/140 | 119/140 | 117/140 |
| Sau review 13/12, chỉ Gemini | 132/140 | 135/140 | 138/140 | 136/140 |
| Sau review 13/12, kết hợp như backend | 130/140 (92,9%) | 133/140 | 138/140 | 136/140 |

P8-MODEL đo bằng Gemini thật (gemini-3.5-flash-lite, mỗi câu hỏi một lần) qua `ChatQualityWishesLiveIT` và
`scripts/ai/evaluation/run_p8_live.py`: tin nhắn được hỏi như câu tiếp theo của một lượt tìm xe, có đoạn kiến thức như
khi chạy thật. Prompt không chỉnh theo bộ này. Đây là số đo một lần chạy, có thể dao động giữa các lần gọi.

Sau review 13/12 (cùng ngày): khi Gemini có trả cách đọc thì Gemini quyết mọi nhãn, kể cả "không có mong muốn"; luật
quyết nhãn Gemini vừa muốn vừa từ chối, và mọi nhãn khi Gemini không trả cách đọc (ví dụ criteria 8 khóa, hoặc khi chấm
câu Gemini xếp vào trả lời kiến thức). Luật lấy ý sau cùng của khách cho từng nhãn giữa các câu và các vế; "cả hai đều không
cần" không phủ vế sau bắt đầu bằng "nhưng / vẫn cần / mà cần / chỉ cần". Hai quyết định trái nhau trong cùng một vế chưa
tách được.
Lần gọi Gemini lỗi tính là sai cho cả "chỉ Gemini" và "kết hợp", vì khách nhận thông báo lỗi chứ không nhận cách đọc của
luật. Các dòng "sau review" chấm lại từ câu trả lời Gemini đã ghi (`-Dp8.replay`), không gọi lại; v2 lấy lần đo sau
P8-CITE (cbd8b78c), v3 lần đo của P8-MODEL. Bộ chấm kiểm SHA của CSV mỗi lần nạp. Các dòng P8-MODEL cũ giữ để đối chiếu;
chúng tính lỗi Gemini theo luật nên hơi cao hơn thực tế. Bản ghi cũ không lưu nhãn Gemini vừa muốn vừa từ chối, nên lần
chấm lại chưa phản ánh cách xử lý nhãn đó; lần đo mới ghi thêm `unsure` và tên model (`meta.json`).
