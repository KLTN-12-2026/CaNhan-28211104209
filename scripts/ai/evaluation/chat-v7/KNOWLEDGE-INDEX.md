# Mã kiến thức KDrive (2026-12-04-v8) — dùng để ghi cột ma_kien_thuc

Sinh tự động bởi `compile_heldout_v7.py index`; không sửa tay.
Mỗi dòng là một mục mà trợ lý có câu trả lời: mã, nhóm, chủ đề và câu trả lời.
Bảng chỉ để tra mã **sau khi** bạn đã viết câu hỏi theo cách của mình. Không chép cách hỏi ở cột chủ đề.

| Mã | Nhóm | Chủ đề | Câu trả lời |
|---|---|---|---|
| K-A01 | Trợ lý chat | Trợ lý KDrive làm được gì? | Mình trả lời câu hỏi về dịch vụ thuê xe tự lái KDrive (quy trình thuê, giấy tờ, chi nhánh, hủy đơn…) và giúp gợi ý xe khi bạn cho biết ngày, nơi nhận/trả, số người và ngân sách. Mình không đặt, hủy hay sửa đơn thay bạn; giá và lịch xe luôn do hệ thống kiểm tra lại khi bạn đặt. |
| K-A02 | Trợ lý chat | Mỗi ngày hỏi được bao nhiêu câu? | Mỗi tài khoản có 10 câu hỏi AI mỗi ngày (làm mới lúc 0 giờ). Hết lượt, bạn vẫn tìm xe bằng trang Tìm xe hoặc gọi hotline mẫu 10008888 (số minh họa trong bản demo). |
| K-A03 | Trợ lý chat | Ai được dùng trợ lý? | Khách hàng đã đăng nhập tài khoản. Khách chưa đăng nhập cần đăng nhập để dùng. |
| K-A04 | Trợ lý chat | Trợ lý có lưu nội dung trò chuyện không? | Không. Nội dung chỉ được giữ trong lúc bạn đang mở trò chuyện; tải lại trang, đăng xuất hoặc đổi tài khoản sẽ xóa. Đừng nhập số điện thoại, email hay số giấy tờ vào ô chat. |
| K-B01 | Đặt xe, giá, cọc | Quy trình thuê xe gồm những bước nào? | (1) Chọn xe, ngày nhận/trả và chi nhánh nhận/trả để xem báo giá; (2) khai báo GPLX và tải ảnh hai mặt; (3) gửi yêu cầu thuê — đơn ở trạng thái chờ xác nhận; (4) nhân viên chi nhánh nhận kiểm tra hồ sơ và xác nhận, hợp đồng được phát hành khi xác nhận; (5) nhận xe tại chi nhánh trong ngày nhận; (6) trả xe tại chi nhánh trả đã chọn; (7) đơn hoàn tất và có hóa đơn. |
| K-B02 | Đặt xe, giá, cọc | Giá thuê tính thế nào? | Tính theo số ngày giữa ngày nhận và ngày trả theo lịch Việt Nam (ví dụ nhận 17/10, trả 21/10 là 4 ngày), nhân giá thuê theo ngày của xe, cộng phí tuyến nếu nhận và trả ở hai chi nhánh khác nhau. Tiền tính bằng VND tròn đồng. Giá chính xác hiển thị ở bước báo giá. |
| K-B03 | Đặt xe, giá, cọc | Phí tuyến là bao nhiêu? | Phí tuyến phụ thuộc cặp chi nhánh nhận–trả và được hiển thị trong báo giá. Trợ lý chỉ nêu con số lấy từ hệ thống tại thời điểm hỏi. |
| K-B04 | Đặt xe, giá, cọc | Đơn chờ xác nhận được giữ bao lâu? | Yêu cầu thuê được giữ lịch tối đa 2 giờ và không quá hết ngày nhận xe; quá hạn mà chưa được xác nhận thì đơn hết hiệu lực. |
| K-B05 | Đặt xe, giá, cọc | Gợi ý xe của trợ lý có giữ chỗ không? | Không. Gợi ý chỉ dựa trên dữ liệu tại lúc hỏi; khi bạn đặt, hệ thống kiểm tra lại giá, lịch và GPLX. |
| K-B06 | Đặt xe, giá, cọc | Có thanh toán online không? | Bản hiện tại không thanh toán online thật. |
| K-B07 | Đặt xe, giá, cọc | Có phải đặt cọc không? | KDrive dùng cọc giữ chỗ cho đơn có yêu cầu cọc: cọc bằng 30% tiền thuê (làm tròn lên đồng, không tính phí tuyến) và được tính vào tiền thuê, không phải tiền đảm bảo thiệt hại. Sau khi nhân viên chi nhánh nhận duyệt hồ sơ GPLX, bạn có tối đa 30 phút để chuyển khoản theo mã QR của đơn (không vượt quá thời hạn giữ lịch của đơn). Nhân viên đối chiếu khoản chuyển; khi đủ cọc, đơn được xác nhận và hợp đồng được phát hành. Bấm "đã chuyển" chưa có nghĩa là tiền đã được ghi nhận. |
| K-C01 | Giấy phép lái xe | Thuê xe cần giấy tờ gì? | Bạn cần khai báo GPLX còn hiệu lực đến hết ngày trả xe, phù hợp số chỗ và hộp số của xe, và tải ảnh hai mặt GPLX (JPEG/PNG, tối đa 5 MB mỗi mặt) trước khi gửi yêu cầu thuê. Nhân viên kiểm tra hồ sơ trước khi xác nhận và đối chiếu bản gốc khi giao xe. |
| K-C02 | Giấy phép lái xe | Bằng lái theo hệ mới 2025 có dùng được không? | Có. Hệ thống xét cả GPLX hệ cũ (trước 2025) và hệ mới 2025, dựa trên số chỗ ngồi, hộp số và hạn dùng, không chỉ dựa vào tên hạng. |
| K-C03 | Giấy phép lái xe | Ảnh GPLX có được gửi cho AI không? | Không. Ảnh là dữ liệu riêng tư, chỉ nhân viên chi nhánh nhận xem khi kiểm tra đơn; không gửi cho AI. |
| K-C04 | Giấy phép lái xe | Đổi ảnh GPLX thì sao? | Thay ảnh hoặc sửa thông tin GPLX sẽ làm hồ sơ phải được kiểm tra lại. |
| K-D01 | Nhận và trả xe | Nhận và trả xe ở đâu? | Tại các chi nhánh KDrive đang hoạt động, theo tuyến nhận–trả được mở; không nhận/trả ở địa chỉ tùy ý. Danh sách chi nhánh lấy từ hệ thống. |
| K-D02 | Nhận và trả xe | Có nhận xe ở chi nhánh này và trả ở chi nhánh khác được không? | Được nếu tuyến giữa hai chi nhánh đang mở; có thể có phí tuyến, hiển thị trong báo giá. |
| K-D03 | Nhận và trả xe | Có đổi điểm trả giữa chuyến được không? | Hiện chưa hỗ trợ đổi điểm trả giữa chuyến; xe trả tại chi nhánh đã chọn khi đặt. |
| K-D04 | Nhận và trả xe | Nhận xe khi nào? | Đơn theo ngày được giao xe trong ngày nhận đã đặt. |
| K-D05 | Nhận và trả xe | Trả xe sớm có được giảm tiền không? Trả muộn bị tính thế nào? | KDrive đang thử nghiệm chính sách trả xe cho đơn theo ngày nhận và trả cùng một chi nhánh; nếu áp dụng, chính sách hiện trong báo giá và bạn xác nhận khi đặt. Theo chính sách này: trả sớm không tự giảm tiền và xe vẫn giữ lịch đến ngày trả đã đặt; trả muộn tính thêm theo số ngày (lịch Việt Nam) vượt quá ngày trả, nhân với giá thuê/ngày đã lưu trong đơn, không có tiền phạt thêm. |
| K-D06 | Nhận và trả xe | Có gia hạn thuê được không? | Hiện chưa hỗ trợ gia hạn hoặc dời lịch trong hệ thống; liên hệ chi nhánh để được hướng dẫn. |
| K-E01 | Hủy đơn, hoàn tiền | Tôi có tự hủy đơn được không? | Bạn tự hủy được nếu còn ít nhất 24 giờ trước mốc nhận xe (đơn theo ngày lấy đầu ngày nhận làm mốc). Sát giờ hơn thì nhân viên xử lý và ghi lý do. |
| K-E02 | Hủy đơn, hoàn tiền | Hủy đơn có được hoàn tiền không? | Với đơn có cọc giữ chỗ: chưa có khoản nào được ghi nhận thì không có gì để hoàn; bạn hủy trước mốc nhận ít nhất 24 giờ hoặc KDrive từ chối/không cung cấp được xe → hoàn toàn bộ; hủy sát giờ hoặc không đến nhận xe → quản trị viên quyết định mức hoàn từ 0–100% và ghi lý do; tiền đến muộn, đơn không xác nhận được hoặc chuyển thừa → hoàn toàn bộ phần không áp dụng. Yêu cầu hoàn đã được duyệt hay đang xử lý chưa có nghĩa là đã hoàn xong. |
| K-F01 | Hợp đồng, đánh giá, sự cố | Tôi xem hợp đồng và hóa đơn ở đâu? | Trong mục đơn thuê của bạn: hợp đồng có khi đơn được xác nhận, hóa đơn có khi đơn hoàn tất. Hóa đơn thể hiện giá trị dịch vụ, không phải chứng từ đã thanh toán. |
| K-F02 | Hợp đồng, đánh giá, sự cố | Tôi đánh giá xe được không? | Được, mỗi đơn đã hoàn tất được gửi một đánh giá. |
| K-F03 | Hợp đồng, đánh giá, sự cố | Xe gặp sự cố thì sao? | Bạn có thể báo sự cố cho chuyến đã nhận xe, kể cả sau khi trả, miễn thời điểm xảy ra nằm trong thời gian bạn giữ xe. Nhân viên thẩm định; hệ thống không tự trừ tiền của bạn. |
| K-F04 | Hợp đồng, đánh giá, sự cố | Trong quá trình di chuyển nếu xe xảy ra trục trặc thì ai sẽ chịu trách nhiệm? | Theo hợp đồng, nếu xe gặp sự cố kỹ thuật không do lỗi của bạn, KDrive có trách nhiệm hỗ trợ bạn. Bạn báo ngay cho chi nhánh hoặc qua hệ thống và không tự ý sửa xe. Bạn chỉ chịu phần thiệt hại do lỗi của mình mà bảo hiểm hoặc bên khác không chi trả; nhân viên thẩm định, hệ thống không tự trừ tiền của bạn. Cách hỗ trợ cụ thể (cứu hộ, đổi xe, hoàn tiền) vui lòng hỏi chi nhánh hoặc hotline mẫu 10008888. |
| K-H01 | Khi dùng xe | Nhận xe cần mang theo gì? | Bạn mang giấy phép lái xe bản gốc (đúng GPLX đã khai báo trên hệ thống) để nhân viên đối chiếu khi giao xe; nhân viên và bạn cùng kiểm tra tình trạng xe và ký biên bản giao xe. |
| K-H02 | Khi dùng xe | Xăng/nhiên liệu tính thế nào? | Khi giao, xe có khoảng 50% nhiên liệu. KDrive không tính chi phí nhiên liệu khi bạn trả xe. |
| K-H03 | Khi dùng xe | Có giới hạn số km không? | KDrive hiện chưa áp dụng giới hạn số km. |
| K-H04 | Khi dùng xe | Bị phạt nguội trong thời gian thuê thì sao? | Vi phạm giao thông phát sinh trong thời gian bạn giữ xe do bạn chịu, xác định theo chứng cứ về thời điểm vi phạm. |
| K-H05 | Khi dùng xe | Xe có bảo hiểm không? | Xe được chi nhánh hỗ trợ bảo hiểm; chi tiết quyền lợi và mức chi trả vui lòng hỏi chi nhánh hoặc hotline mẫu 10008888. Khi có sự cố, nhân viên thẩm định và tách phần bảo hiểm/bên khác chi trả; hệ thống không tự trừ tiền của bạn. |
| K-H06 | Khi dùng xe | Có cần thế chấp tài sản (xe máy, giấy tờ) không? | Không cần thế chấp tài sản hay để lại giấy tờ; KDrive dùng cọc giữ chỗ (xem K-B07). |
| K-H07 | Khi dùng xe | Có giao xe tận nhà không? | KDrive hiện chưa hỗ trợ giao xe tận nhà; bạn nhận và trả xe tại chi nhánh. |
| K-H08 | Khi dùng xe | Người nước ngoài/bằng quốc tế thuê được không? | KDrive hiện chỉ hỗ trợ giấy phép lái xe Việt Nam (hệ cũ và hệ 2025). |
| K-H09 | Khi dùng xe | Có dịch vụ kèm tài xế không? | KDrive chỉ cho thuê xe tự lái; hiện chưa có dịch vụ thuê xe kèm tài xế. |
