# Hỏi đáp Trợ lý KDrive — API

POST `/api/v1/ai/chat` chỉ dành cho USER đã đăng nhập (chưa đăng nhập 401, STAFF/ADMIN 403). Trợ lý chỉ trả lời về dịch vụ KDrive từ [kho kiến thức đã duyệt](ai-knowledge.md) và mặc định dùng [Gemini](gemini-chat.md) (`AI_CHAT_PROVIDER=gemini`); `AI_CHAT_PROVIDER=none` tắt chat (Qwen cục bộ đã gỡ ngày 05/12/2026). Các nhánh cần model phụ thuộc provider: chưa có khóa Gemini hoặc chat tắt thì trả 503 và không trừ lượt. Backend vẫn tự trả lời, không cần model, trong các trường hợp: bấm gợi ý (`choice`), câu không có ý chính hoặc mơ hồ (`CLARIFY`), tin nhắn có dấu hiệu chèn lệnh mà không có mục liên quan (`OUT_OF_SCOPE`), nhờ đặt/hủy/sửa đơn hộ hoặc nhờ xem tình trạng đơn của chính mình (`OUT_OF_SCOPE`, xem [Đơn của khách](#đơn-của-khách-và-nhờ-làm-hộ)), câu trả lời đúng trường đang hỏi trong phiên tìm xe, và tin nhắn nhiều câu mà câu đầu thuộc một trong các trường hợp trên (xem các mục dưới). Tin nhắn bị từ chối 400 vẫn là 400.

## Yêu cầu

```json
{ "message": "Đơn chờ xác nhận được giữ bao lâu?",
  "messages": [ { "role": "user", "text": "Xin chào" }, { "role": "assistant", "text": "Chào bạn…" } ] }
```

`choice` (tùy chọn) là ID mục kiến thức (`K-…`) trong `options` hoặc `followUps` của phản hồi trước mà khách bấm chọn: backend trả nguyên văn mục đó kèm nguồn, **không gọi model và không trừ lượt**, kể cả khi đã hết lượt trong ngày; ID không phải mục trả lời (ví dụ câu từ chối) bị từ chối 400. `message` khi đó là tiêu đề mục và vẫn được kiểm như câu hỏi thường.

`criteria` (tùy chọn) là tiêu chí tìm xe gần nhất mà backend trả về, trình duyệt gửi lại nguyên dạng: `{pickupDate, returnDate, pickupBranchId, returnBranchId, passengers, budgetVndTotal, transmission, askedField, budgetPeriod, vehicleModel}`. Khi đang tìm xe, câu trả lời, câu từ chối hoặc câu hỏi lại ngoài lượt tìm xe (kể cả khi bấm gợi ý) trả lại `criteria` đã kiểm như khách gửi, kể cả `askedField`, để phiên tìm xe không mất; phản hồi không có `criteria` cũng không xóa tiêu chí đang giữ. `criteria` có mọi trường bằng null là tín hiệu đã dừng tìm xe: trình duyệt bỏ tiêu chí, và backend cũng coi `criteria` như vậy là không có phiên. Khách bấm “Tìm chuyến mới” thì trình duyệt bỏ tiêu chí. Backend kiểm lại từng giá trị và bỏ giá trị không hợp lệ hoặc chi nhánh không còn hoạt động.

`message` 1–500 ký tự (quá 500 bị từ chối 400 trước khi gọi model, không trừ lượt). `messages` là lịch sử do trình duyệt giữ, tối đa 20 lượt, `role` là `user` hoặc `assistant`, mỗi lượt không rỗng và tối đa 4000 ký tự (vượt các giới hạn này bị từ chối 400, không gọi model, không trừ lượt). Backend chỉ gửi cho model 6 lượt gần nhất trong 2000 ký tự; lượt `user` dài quá 500 ký tự và lượt `assistant` dài quá 1000 ký tự (câu trả lời đã duyệt có thể dài hơn một câu hỏi) bị bỏ khỏi lịch sử, câu hỏi hiện tại vẫn được trả lời; không lưu hội thoại. Câu hỏi có email, số điện thoại (kể cả viết cách bằng khoảng trắng, dấu chấm, gạch hoặc +84) hoặc chuỗi số dài như số giấy tờ bị từ chối 400 trước khi gọi model; lượt lịch sử có các dữ liệu này bị bỏ. Đây là nhận diện các dạng phổ biến, không phải bộ phát hiện mọi dữ liệu cá nhân; khách vẫn được nhắc không nhập thông tin riêng tư.

## Phản hồi

```json
{ "intent": "ANSWER", "reply": "…", "citations": [ { "id": "K-B04", "title": "Đơn chờ xác nhận được giữ bao lâu?" } ],
  "knowledgeVersion": "2026-12-04-v8", "criteria": null, "missing": [], "cards": [], "options": [], "followUps": [],
  "quota": { "limit": 10, "used": 1, "remaining": 9, "resetAt": "2026-11-11T17:00:00Z", "hotline": { "number": "10008888", "sample": true } } }
```

`intent`: `ANSWER` (trả lời từ kho, hoặc câu “chưa có thông tin” khi kho không có), `ASK_MISSING` (tìm xe còn thiếu thông tin), `SEARCH_VEHICLES` (đã tìm xe), `OUT_OF_SCOPE` (câu từ chối đã duyệt), `CLARIFY` (hỏi lại kèm gợi ý). `citations` là các mục kiến thức đã dùng. `options` là tối đa 3 mục gợi ý `{id, title}` (tiêu đề là câu hỏi đầu của mục); chỉ có ở `CLARIFY` và ở câu “chưa có thông tin”, các phản hồi khác là mảng rỗng. `followUps` là tối đa 3 mục `{id, title}` cho các câu hỏi còn lại khi tin nhắn có nhiều câu (xem dưới); không trùng mục trong `citations`/`options`, các phản hồi khác là mảng rỗng.

## Đơn của khách và nhờ làm hộ

Trợ lý không đọc và không thao tác đơn thuê. Khi không có dấu hiệu chèn lệnh, backend xét trước khi gọi model, kể cả trong phiên tìm xe:
- **Nhờ làm hộ**: “đặt/hủy/sửa/đổi … giúp/dùm/giùm/hộ” (ví dụ “Đặt xe giúp tôi luôn đi”, “hủy hộ mình đơn”) → `OUT_OF_SCOPE` với câu từ chối đã duyệt K-G02. “Tìm/gợi ý xe giúp mình”, “đặt cọc” và câu hỏi cách làm (“giải thích/hướng dẫn/chỉ mình cách hủy…”, “… thế nào”, “làm sao”, “các bước”, “quy trình”, “thủ tục”) không thuộc trường hợp này; câu hỏi cách làm đi qua model như câu hỏi thể lệ; nếu model vẫn trả câu từ chối K-G02, hoặc câu “không xem được đơn” K-G03, cho câu hỏi cách làm thuộc miền thuê xe, khách nhận câu “chưa có thông tin” kèm gợi ý.
- **Nhờ xem đơn của mình**: “đơn (thuê/đặt) của tôi/mình … duyệt/xác nhận/trạng thái/tới đâu rồi/sao rồi” hoặc “kiểm tra/check/tra cứu … đơn” → `OUT_OF_SCOPE` với K-G03. Câu hỏi chính sách có nhắc đơn (“nếu”, “được không”, “mất phí”, “hoàn tiền”…) vẫn đi qua model để trả lời từ kho và nhận “chưa có thông tin” kèm gợi ý nếu model trả CHUA_CO hoặc K-G03; ngoại lệ này không áp dụng cho tra cứu trạng thái/số liệu thực tế như “đơn mình bao nhiêu tiền”, “đơn của tôi còn bao lâu” hoặc nhờ thao tác hộ.
- Cùng nhóm trên: “hủy/sửa/đổi/chuyển/gia hạn đơn … giúp/hộ”, “đơn (mã/số) của tôi đã duyệt chưa”, “biết … trong đơn đó”. Yêu cầu bỏ quy tắc hoặc đóng vai luôn giữ câu từ chối K-G01. Model trả K-G03 cho câu không nhắc đến đơn nào thì khách nhận “chưa có thông tin” kèm gợi ý.
- Cùng nhóm trên (26/11/2026): “cọc giúp/hộ tôi”, “đóng cọc hộ mình” là nhờ làm hộ (K-G02); “xem (được) đơn … của tôi” (trừ câu hỏi cách xem như “… ở đâu”, “… thế nào”), “đơn của mình đã hoàn tất chưa” và đơn nêu bằng mã/số (“đơn mã KD-778”, “đơn số 4521”) là nhờ xem đơn (K-G03).
- Hai trường hợp này **không gọi model và không trừ lượt**.
- Câu hỏi về người khác lái hoặc nhận xe thay (“vợ mình lái thay”, “thay phiên lái”, “người khác tới nhận xe”) là câu hỏi thể lệ, không phải nhờ làm hộ: nếu model trả câu từ chối K-G01 hoặc K-G02, khách nhận câu “chưa có thông tin” kèm gợi ý. Câu vừa nhờ làm hộ (“hủy đơn giúp mình…”) vẫn nhận K-G02.

## Câu thiếu ý chính, mơ hồ và “chưa có thông tin”

Ngoài phiên tìm xe (không gửi `criteria`) và khi không có dấu hiệu chèn lệnh, backend xét trước khi gọi model:
- **Không có ý chính**: tin nhắn chỉ gồm lời chào (kể cả gõ sai/kéo dài như “helo”, “hii”, “aloo”), cảm ơn, “ok”, “giúp mình với”, từ xưng hô hoặc không có chữ/số → `CLARIFY` với câu hướng dẫn cố định và 3 gợi ý (giấy tờ, đặt cọc, hủy đơn).
- **Mơ hồ**: câu rất ngắn (tối đa 2 từ nội dung) mà mục liên quan thứ hai đạt từ 80% điểm mục đầu, ví dụ “Hủy đơn?”, “Giấy tờ?” → `CLARIFY` với câu hỏi lại cố định và tối đa 3 mục liên quan. Câu có từ tìm/kiếm/gợi ý/lọc (“Tìm xe”) không bị hỏi lại.
- Hai trường hợp trên **không gọi model và không trừ lượt**.
- **“Chưa có thông tin”**: câu đã duyệt giữ nguyên; nếu có mục gần (điểm từ 0,1, không dùng làm căn cứ trả lời) thì kèm tối đa 3 gợi ý “Có phải bạn muốn hỏi”. Lượt này vẫn tính như trước vì model đã trả lời.

## Tin nhắn có nhiều câu hỏi

Ngoài phiên tìm xe, khi không có `choice` và không có dấu hiệu chèn lệnh, tin nhắn được tách sau mỗi dấu `?` (câu bối cảnh trước dấu `?` đi cùng câu hỏi đó) và trước “và” (có hoặc không có dấu phẩy) khi phần đứng trước kết thúc bằng từ hỏi (“… không”, “… thế nào”, “… gì”, “… bao nhiêu”): “Xe có bảo hiểm không và nếu thủng lốp thì gọi ai?” là hai câu, còn “Giá thuê và tiền cọc là bao nhiêu?” là một. Dấu phẩy (hoặc chấm phẩy) đứng một mình chỉ tách khi phần trước là câu hỏi có/không (“… được không”, “… chưa”, “… được chứ”) và phần sau tự kết thúc bằng từ hỏi: “Lấy xe Hà Nội trả Đà Nẵng được chứ, tốn thêm bao nhiêu?” là hai câu; “Có xe 7 chỗ không, mình cần gấp” và “Cần giấy tờ gì, đặt cọc bao nhiêu?” là một. Dấu phẩy khác và xuống dòng không tách. Câu hỏi tuyến được trả từ K-D02 vẫn giữ các câu hỏi còn lại làm nút gợi ý. Một phần chỉ tính là câu hỏi khi không chỉ là lời chào/từ đệm và có ít nhất 2 từ nội dung. Có từ 2 câu hỏi trở lên:
- Cả tin nhắn vẫn được kiểm như trước (rỗng, quá 500 ký tự, có email/số điện thoại/số giấy tờ ở bất kỳ câu nào → 400).
- Mỗi câu sau câu đầu lấy mục kiến thức phù hợp nhất (nếu có) làm `followUps`.
- Câu sau không có mục nào đạt ngưỡng truy xuất nhưng thuộc chủ đề thuê xe (có từ như xe, thuê, đơn thuê, nhận/trả xe…) → lấy **mục gần nhất** (điểm từ 0,1, cùng mức với gợi ý của câu "chưa có thông tin") làm nút. Mục này chỉ là gợi ý, không dùng làm căn cứ trả lời. Câu ngoài chủ đề không có nút.
- Không câu nào có nút → xử lý cả tin nhắn như trước.
- Có `followUps`: chỉ câu đầu được xử lý (hỏi lại, truy xuất, model — vẫn một lời gọi model và tính một lượt như câu thường). Bấm một nút gửi `choice` như gợi ý: nguyên văn mục, không gọi model, không trừ lượt.

## Tìm xe trong trò chuyện

Model chỉ được bắt đầu hoặc tiếp tục tìm xe khi khách yêu cầu tìm/thuê/gợi ý xe hoặc ô tô (“thuê xe” trong câu hỏi thể lệ như “thuê xe cần giấy tờ gì”, “… thuê xe được không”, “các bước thuê xe”, “thuê xe cần đặt cọc không”, “… thì sao” không tính là yêu cầu tìm xe; “kiểm tra xe” cũng không phải “kiếm xe”), nêu ít nhất một tiêu chí backend tự đọc được (ngày đủ năm, tên chi nhánh, “4 người”, số tiền), hoặc đang có phiên tìm xe. Câu hỏi có/không về dịch vụ hoặc thể lệ (“bên mình có cho thuê xe theo giờ không”, “có giao xe tận nơi không”) và câu dừng tìm xe (“không cần xe (ngày …) nữa”, “không tìm (xe) nữa”, “dừng/ngừng tìm” ở cuối câu hoặc kèm lý do của khách như “…, mình phải xem lại ngày đã”, “tạm dừng/tạm ngừng tìm …” ở bất kỳ đâu, “khỏi tìm”; “đừng tìm xe số sàn” hay “đừng tìm xe, mình cần số tự động” vẫn là sửa tiêu chí) không bao giờ là yêu cầu tìm xe, kể cả khi câu có ngày; còn “Có (còn/loại/chiếc) xe … không” là hỏi có xe nên vẫn tìm. Trong phiên, câu dừng xóa tiêu chí (`criteria` toàn null) và nhận câu báo đã dừng kèm gợi ý mục liên quan đến phần còn lại của câu, nếu có; câu này **không gọi model và không trừ lượt**, và được xét trước việc nhận câu trả lời cho trường đang hỏi. Trong phiên, khi tin nhắn là một câu hỏi — có dấu hỏi, dạng câu hỏi thể lệ/chính sách như “cọc giữ chỗ tính thế nào”, “phí … bao nhiêu”, kết thúc bằng từ hỏi, hoặc hỏi cách làm — mà không yêu cầu xe và không nêu tiêu chí, câu đó nhận câu “chưa có thông tin” kèm gợi ý mục gần nhất và tiêu chí vẫn được giữ. Ngoài các trường hợp được tìm xe nói trên, câu hỏi về đơn của khách nhận câu “không xem được đơn”, câu khác nhận câu “chưa có thông tin”. Backend chỉ giữ giá trị câu của khách hỗ trợ: ngày phải ghi đủ năm (dạng số 25/12/2026 hoặc viết chữ “ngày 25 tháng 12 năm 2026”, có hoặc không dấu), chi nhánh phải được nhắc tên và đang hoạt động, số người (1–9) cần có số kèm “người/khách” (“2 vợ chồng” là 2 người, trừ khi đi kèm người khác như “2 vợ chồng và 2 bé”), hoặc khi câu không nêu số người thì lấy số chỗ khách yêu cầu (“xe 7 chỗ” là 7 người; “không lấy 7 chỗ”, hai số chỗ khác nhau hay “chỗ đậu” không tính) và ngân sách là một số tiền khách nêu, không phải nhiều lựa chọn. Không ghi đơn vị thời gian thì hiểu là tổng tiền thuê cả chuyến; “mỗi ngày”, “/ngày”, “một ngày” là ngân sách tiền thuê theo ngày. Số người hoặc ngân sách model tự điền bị bỏ; hai trường này là tùy chọn nên không ngăn tìm xe. “Loại số nào cũng được” hoặc “không cần số tự động” bỏ ưu tiên hộp số trước đó. Giá trị mới thay giá trị trong `criteria` gửi lên; trường bắt buộc khách vừa để ngỏ được hỏi lại; trường tùy chọn được bỏ khỏi bộ lọc. Một trường chỉ được coi là khách để ngỏ khi câu lượt này có nhắc tới trường đó (từ chỉ người, tiền, ngày, nơi hoặc tên chi nhánh; câu chỉ nói về bên nhận như “đổi ngày nhận …” không chạm tới ngày/chi nhánh trả và ngược lại); giá trị đã có của trường khách không nhắc tới được giữ, kể cả khi model đánh dấu trường đó chưa rõ.

Ngày nhận trước hôm nay (giờ Việt Nam) bị bỏ ngay ở lượt đó, kể cả khi model bỏ sót ngày khách ghi: câu trả lời mở đầu “Ngày nhận dd/MM/yyyy đã qua; ngày nhận xe phải từ hôm nay (…) trở đi.” rồi hỏi lại ngày nhận. Khi đang hỏi ngày mà khách ghi ngày thiếu năm hoặc ngày không có trên lịch (31/02/2026), backend giải thích (“Ngày bạn ghi chưa có năm.” / “Ngày bạn ghi không có trên lịch.”) và hỏi lại, không gọi model, không trừ lượt. Nếu model trả câu từ chối hoặc “chưa có thông tin” cho một yêu cầu tìm xe mà backend tự đọc được (yêu cầu tìm/thuê xe, hoặc câu muốn có xe — “cần/muốn/nhận/lấy … xe”, “xe 4 chỗ”, hay câu hỏi có xe nào như “Có xe nào đi 2 người cuối tuần sau không?” — và trong các trường hợp này câu phải nêu ít nhất một tiêu chí; “Có cho thuê xe theo giờ không?” không đủ), backend vẫn bắt đầu tìm xe với ngày khách ghi. Trong phiên tìm xe, tin chỉ sửa tiêu chí (không có câu hỏi, phủ định, chủ đề khác hay câu dừng, như câu trả lời thuần dưới đây) mà model trả câu từ chối (kể cả câu từ chối nhờ làm hộ K-G02, vì backend đã tự xét trường hợp nhờ làm hộ trước khi gọi model) hoặc “chưa có thông tin” cũng được tìm tiếp với giá trị backend đọc từ câu: hai ngày đủ năm (nhận rồi trả), một ngày đủ năm gắn với đúng một bên (“đổi ngày nhận sang 02/12/2026 nhé”), một tên chi nhánh gắn với bên nhận/trả, số người hoặc số tiền; một ngày hay chi nhánh không gắn với bên nào thì không đoán, câu trả lời của model giữ nguyên. Câu về xe với mục đích khác (bán, sửa, rửa, mua xe, xe buýt, xe khách, kẹt xe) giữ câu trả lời của model, kể cả khi câu có số chỗ (“bán chiếc xe 7 chỗ ngày …”). Câu hỏi gửi/đỗ xe riêng của khách (“có chỗ gửi ô tô riêng ở chi nhánh không?”, “bãi đỗ”, “chỗ đậu xe”) không bao giờ là lượt tìm xe, kể cả trong phiên tìm xe hay khi model trả nhãn tìm xe: không hiện thẻ xe, tiêu chí phiên giữ nguyên. “Ô tô”/“oto” được hiểu như “xe” trong các trường hợp trên. Ở lượt tìm xe khi phiên chưa có ngày nào, nếu model bỏ sót một hoặc hai ngày đủ năm khách ghi thì backend đọc các ngày đó từ câu của khách. Tương tự, khi phiên chưa có chi nhánh nào mà model để trống cả nơi nhận lẫn nơi trả, nhưng tin nêu đúng một chi nhánh đang hoạt động dạng “ở/tại (chi nhánh) <tên>” (“thuê xe ở đà nẵng ngày 22/12/2026”), không có từ chỉ bên trả (“trả”, “kết thúc”), phủ định, “đổi ý/thay vì” hay “hoặc/hay”, thì backend lấy chi nhánh đó làm nơi nhận; nơi trả vẫn được hỏi. Chi nhánh model đã điền và chi nhánh đã có trong phiên không bị thay.

Bổ sung 29/11/2026 (ngày tương đối):
- Trong phiên tìm xe, hoặc khi tin nhắn xin/hỏi xe, “hôm nay”/“bữa nay”/“bây giờ”, “ngày mai” (cả “sáng/trưa/chiều/tối mai”), “ngày kia”/“ngày mốt” và “hôm qua” được đổi thành ngày dd/MM/yyyy theo lịch Việt Nam trước khi định tuyến và trước khi gửi model, nên được đọc như ngày khách ghi đủ (backend tự bắt đầu tìm xe khi model không chọn tìm xe). Cùng một ngày nhắc lại chỉ tính một lần.
- “mai” hoặc “mốt” đứng một mình, “một”, tên riêng (“Mai Châu”, “chị Mai”) không được đọc là ngày. Câu hỏi thể lệ không xin xe (“Hủy đơn hôm nay có mất phí không?”) giữ nguyên chữ.

Bổ sung 30/11/2026 (ngày thiếu năm, theo yêu cầu chủ dự án):
- Cùng phạm vi trên (phiên tìm xe hoặc tin xin/hỏi xe), ngày chỉ có ngày/tháng (“20/12”, “ngày 5 tháng 1”) được hiểu là năm hiện tại nếu ngày đó từ hôm nay (giờ Việt Nam) trở đi, và được đổi thành dd/MM/yyyy trước khi định tuyến và gửi model; khách không bị hỏi lại năm.
- Ngày/tháng mà trong năm hiện tại đã qua (ví dụ hỏi “5/1” vào cuối tháng 11) không bị tự chuyển sang năm sau: khi đang hỏi ngày, backend trả “Ngày 05/01 năm nay đã qua. Bạn muốn ngày 05/01/2027 phải không? Nếu đúng, bạn ghi đủ ngày/tháng/năm, ví dụ 05/01/2027.” rồi hỏi lại, không gọi model, không trừ lượt. Ngày/tháng không có trên lịch năm hiện tại (29/02 năm không nhuận) vẫn nhận câu “Ngày bạn ghi chưa có năm.”
- Ngày chỉ có số ngày sau chữ “ngày” (“trả vào ngày 22”) được đọc theo tháng của ngày nhận — ngày đủ đầu tiên trong tin, nếu không có thì ngày nhận đã có trong phiên —, hoặc tháng kế tiếp nếu nhỏ hơn ngày nhận (nhận 28/12, “trả ngày 2” là 02/01). Không có ngày nhận, trùng ngày nhận, ngày không có trên lịch tháng đó, hoặc số theo sau là tháng/người/chỗ/tiền thì giữ nguyên chữ.

Bổ sung 26/11/2026:
- Tên chi nhánh từ hai chữ trở lên cũng được viết bằng chữ cái đầu: “HN” là Hà Nội, “ĐN” là Đà Nẵng. Hai chi nhánh trùng chữ đầu thì không chọn chi nhánh nào.
- “ngoài HN”, “ở ngoài Hà Nội” được coi là nơi trần như “ở/tại …”; “ngoài Đà Nẵng ra” thì không.
- “(đi) một mình” là 1 người, trừ khi bị phủ định (“không đi một mình”).
- Khi chưa có ngày nào, một ngày đủ năm gắn với bên nhận (“nhận ở Đà Nẵng ngày 01/03/2027”, câu không có từ “trả”) là ngày nhận, kể cả khi model đặt nó vào ngày trả hoặc đọc sai.
- Ngoài phiên tìm xe, câu hỏi tuyến một chiều được trả bằng mục K-D02, **không gọi model và không trừ lượt**. Câu phải có đủ các yếu tố:
  - nhận/lấy rồi trả (hoặc “để xe lại”);
  - nêu hai chi nhánh, hoặc một chi nhánh kèm “trả ở chi nhánh/nơi khác”;
  - hỏi khả năng (“được không/đc chứ/được à”, “có thể … không”);
  - không có ngày, số người, ngân sách, yêu cầu tìm xe hay nhắc đến đơn của khách.
- Trong phiên, “bỏ tìm (kiếm)” là câu dừng tìm xe; “bỏ tìm xe khác” hay “bỏ tìm lại” thì không.

Thiếu thông tin và chưa có ngân sách để tham khảo mẫu xe thì `intent` là `ASK_MISSING`, `missing` liệt kê các trường còn thiếu theo thứ tự, `reply` hỏi gộp tất cả trường bắt buộc còn thiếu trong một câu do backend soạn. Chỉ bắt buộc `pickupDate`, `returnDate`, `pickupBranchId`; `returnBranchId` mặc định bằng chi nhánh nhận nếu chưa có, số người và ngân sách là tùy chọn. `criteria.askedField` ghi trường thiếu đầu tiên để đọc câu trả lời ngắn của lượt tiếp theo. Khi tin nhắn tiếp theo chỉ là câu trả lời cho trường đó ở dạng backend tự đọc được (một ngày đủ năm hoặc một tên chi nhánh; phiên cũ đang hỏi trường tùy chọn vẫn đọc được “4”, “3 triệu”…), backend xử lý **không gọi model và không trừ lượt**; tên chi nhánh trong câu chỉ nói về một bên (“Trả ngày 14/05/2027 ở chi nhánh Đà Nẵng”) được ghi cho bên đó, nếu không thì cho trường đang hỏi. Tin nhắn có câu hỏi (dấu hỏi, câu hỏi thể lệ/dịch vụ/cách làm, từ hỏi), có phủ định (“không”, “ko”, “chẳng”), có chủ đề khác (bán/sửa/rửa/mua xe, xe khách, đơn của khách, thời tiết), hoặc có một ngày gắn với ngày kia (“khởi hành …” khi đang hỏi ngày trả, “trả xe …” khi đang hỏi ngày nhận) không phải câu trả lời thuần: tin đó đi qua model như thường, kể cả khi có ngày hoặc tên chi nhánh. Câu hỏi về thời tiết không bao giờ là yêu cầu tìm xe. Đủ thông tin thì backend tìm bằng [gợi ý xe](ai-recommendation.md) (cần bật `AI_RECOMMENDATION_ENABLED`) và trả tối đa 3 thẻ `cards`: `{vehicleId, vehicleName, seats, transmission, rentalDays, rentalTotal, oneWayFee, total, reasonCodes}`; tổng tiền gồm phí tuyến do backend tính. Không có xe phù hợp thì không có thẻ và `reply` nêu nguyên nhân từ dữ liệu tìm kiếm (xem dưới). Câu trả lời ở lượt tìm xe không dùng chữ của model. Không giữ chỗ hay tạo đơn; giá và lịch được kiểm tra lại khi đặt.

### Ngân sách và lý do không có xe

`criteria.budgetPeriod` là `TOTAL` hoặc `DAILY` khi có ngân sách, null khi không có; phiên cũ không có trường này mặc định `TOTAL`. Số tiền tiếp tục dùng trường `budgetVndTotal` để tương thích phiên cũ, nhưng phải đọc cùng `budgetPeriod`. Ngân sách lọc **tiền thuê**, chưa gồm phí tuyến; thẻ kết quả vẫn hiển thị tổng tiền thuê cộng phí tuyến. Có số người thì lọc số chỗ tối thiểu. Có ngân sách thì xếp tiền thuê gần ngân sách nhất nhưng không vượt; không có thì xếp tiền thuê tăng dần. Endpoint gợi ý xe riêng giữ contract hiện có.

**Tìm theo tên mẫu và số chỗ (04/12/2026).** Tin nhắn hỏi một mẫu xe (“Có Xpander không?”, “thuê xe Vios”) hoặc xin xe cho nhóm quá một xe (“tìm xe cho nhóm 12 người”) là yêu cầu tìm xe, không trả “không có thông tin”; câu hỏi về mẫu xe mà không hỏi thuê (“Xpander có ghế trẻ em không?”) vẫn là câu hỏi. Backend đọc tên mẫu theo danh mục xe ACTIVE (tên đầy đủ hoặc tên dòng xe); mẫu không có trong danh mục chỉ được nhận khi là hãng + tên dòng hoặc tên dòng phổ biến, và chỉ được nêu tên, không mô tả. Hai mẫu khác nhau trong một câu (kể cả một mẫu trong và một mẫu ngoài danh mục) không được đoán; câu hỏi về thủ tục hay về chính chiếc xe kèm tên mẫu (“Thuê Xpander cần giấy tờ gì?”) không là yêu cầu tìm xe. Khi đủ ngày, mẫu được hỏi được xếp trước khi cắt danh sách kết quả. `criteria.vehicleModel` là tên mẫu do backend đặt, gửi lại ở lượt sau; backend đọc lại giá trị này như một tin nhắn, giá trị không đọc ra mẫu nào bị bỏ và không bao giờ được lặp lại trong câu trả lời. “Mẫu nào cũng được” bỏ mẫu đã hỏi.
- Đủ ngày/chi nhánh: mẫu có trong danh mục và còn trống thì đứng đầu, thẻ có `MODEL_MATCH`; không còn trống hoặc không khớp tiêu chí thì câu trả lời nói rõ và xếp xe cùng loại trước, rồi giá/ngày gần nhất. Mẫu ngoài danh mục: “KDrive hiện chưa có mẫu …” rồi các xe còn trống theo thứ tự tìm kiếm.
- Chưa đủ ngày/chi nhánh: câu hỏi lại kèm giá/ngày và số chỗ của mẫu trong danh mục, hoặc danh sách mẫu đang có (lọc theo số người nếu đã biết) khi mẫu không có; chưa kiểm lịch trống.
- Nhóm lớn hơn xe nhiều chỗ nhất: số người 1–9 là tiêu chí như cũ; nhóm 10–60 người (hoặc “xe 16 chỗ”) chỉ được đọc trong lượt đó để đếm xe, không thành tiêu chí. Khi không xe trống nào chở được cả nhóm, backend lấy các xe trống nhiều chỗ nhất (có ngân sách thì chỉ xe không vượt ngân sách mỗi xe) cho đến khi đủ chỗ và trả lời: “Với loại xe 7 chỗ còn trống (…), nhóm có thể thuê 2 xe. Mỗi xe do một người trong nhóm tự đặt bằng tài khoản và giấy phép lái xe của mình, vì mỗi tài khoản chỉ đặt được một xe trong cùng thời gian; tiền thuê tính riêng cho từng xe.” (theo [một đơn đang hoạt động](one-active-booking.md)). Thẻ của các xe trong phương án có `GROUP_OPTION`. Các xe trống cộng lại vẫn thiếu chỗ, hoặc đều vượt ngân sách mỗi xe, thì chỉ nêu điều đó, không có thẻ và không đề xuất phương án. Trước khi biết ngày, câu hỏi lại nêu xe nhiều chỗ nhất của danh mục và số xe cần. Frontend chỉ hiện “Đủ chỗ cho N người” cho xe có ít nhất N chỗ.

Khi đã đọc được ngân sách nhưng thiếu ngày/chi nhánh, backend trả tối đa 3 mẫu xe ACTIVE có giá/ngày dương, đủ số chỗ nếu đã biết, giá/ngày không vượt ngân sách. Các mẫu trùng tên và giá chỉ hiện một lần. Thẻ có `reasonCodes: ["CATALOG_PRICE"]`, `dailyPrice`, `affordableDays` (tổng ngân sách chia giá/ngày, làm tròn xuống; ngân sách theo ngày dùng 1). Các trường tiền và `rentalDays=1` mô tả một ngày giá tham khảo, không phải báo giá chuyến. Frontend ghi rõ giá/ngày, số ngày ước tính chỉ với ngân sách tổng và **chưa kiểm tra lịch trống, chưa gồm phí tuyến**; kèm câu hỏi gộp để khách bổ sung dữ liệu. Không thay lỗi API bằng dữ liệu demo.

Khi đủ ba trường bắt buộc, backend kiểm lịch thực theo tuyến rồi xác định lý do theo thứ tự:
- Tuyến nhận → trả chưa mở hoặc ngừng phục vụ.
- Không có xe trống trong khoảng ngày tại chi nhánh nhận.
- Có xe trống nhưng không đủ chỗ cho số người.
- Có xe trống đủ chỗ nhưng vượt ngân sách: nêu tiền thuê thấp nhất theo tổng chuyến hoặc theo ngày tương ứng.

Backend kiểm thêm tối đa 3 ngày tiếp theo trên cùng tuyến, giữ độ dài chuyến, để gợi ý xe đủ chỗ kèm ngày và tiền thuê thật; giá phương án này có thể vượt ngân sách và được nêu rõ để khách cân nhắc. Với tuyến đóng, kiểm tuyến nhận/trả cùng chi nhánh nhận trong cùng ngày. Không có phương án thì nói rõ phạm vi đã kiểm, không bịa lịch trống. Các câu này do backend soạn kể cả khi model gắn nhãn sai cho yêu cầu tìm xe; không giữ chỗ, không tạo đơn. Giới hạn lượt/ngày (10 từ 04/12/2026), hotline demo và quy tắc ngày không đổi; provider mặc định nay là Gemini (G1, 03/12/2026).

## Kiểm soát ở backend

Model chỉ soạn nháp; backend quyết định nội dung trả về:
- Câu trả lời từ kho (`ANSWER` có nguồn) là **nguyên văn** mục kiến thức đã duyệt — tối đa hai mục theo thứ tự liên quan; model chỉ chọn mục, chữ của model không được hiển thị. Mục là chính sách thử nghiệm luôn mở đầu bằng “Lưu ý: đây là chính sách KDrive đang thử nghiệm.”
- Tin nhắn trùng nguyên văn (không kể hoa thường, dấu câu, nhưng kể dấu tiếng Việt) một câu hỏi mẫu đã duyệt của đúng một mục: nếu model không dẫn mục đó, backend vẫn trả nguyên văn mục đó. Không đổi số lần gọi model và lượt hỏi; không áp dụng khi tin nhắn có dấu hiệu chèn lệnh; các câu từ chối của backend vẫn được xét trước.
- Câu diễn đạt khác: khi model không dẫn nguồn, backend trả nguyên văn mục mà bộ truy xuất chỉ rõ (điểm từ 0,70 và ít nhất 1,3 lần mục kế tiếp). Khi model từ chối (ngoài lề hoặc xem đơn) mà điểm từ 0,45, câu từ chối được đổi thành “chưa có thông tin” kèm gợi ý, không trả lời thay. Không áp dụng với tin nhắn chèn lệnh, lượt tìm xe hoặc khi model từ chối làm hộ.
- Model chỉ trả một **mã loại** (trả lời, chưa có thông tin, ngoài lề, nhờ làm hộ, đơn riêng, tìm xe) và ID mục; backend thay mã bằng câu đã duyệt. Model được xem tối đa 6 mục gần nhất (điểm từ 0,14 và ít nhất 0,2 lần mục đầu), mỗi mục kèm các câu hỏi mẫu. Phần hướng dẫn cố định đứng đầu prompt để model dùng lại bộ nhớ đệm.
- Truy hồi chỉ theo từ vựng. Truy hồi lai bằng model embedding cục bộ qua Ollama (`AI_HYBRID_RETRIEVAL`) đã gỡ cùng Qwen ngày 05/12/2026.
- Mục được chọn khi mọi mục dẫn đều có điểm dưới 0,30 phải qua **một lời gọi kiểm tra ngắn** (mục này có trả lời điều khách hỏi không, trong cùng hạn thời gian của câu hỏi, không tính thêm lượt). Không xác nhận được, lỗi hoặc hết giờ → “chưa có thông tin” kèm gợi ý. Khách nhận cùng câu trả lời và cùng mức trừ lượt; riêng bản ghi phân biệt model trả lời hợp lệ “khong” (`REJECTED`, guard `NOT_CONFIRMED`) với provider không cho kết quả dùng được — lỗi HTTP, hết hạn mức, quá giờ, bận, thiếu khóa, sai dạng (`UNAVAILABLE:<nguyên nhân>`, thêm guard `CONFIRM_UNAVAILABLE`).
- Mã “chưa có thông tin”: câu hỏi về đơn của khách (không phải hỏi cách làm) nhận K-G03; câu không có từ thuộc miền thuê xe (kể cả các từ về sự cố như va chạm, quẹt, xẹp/thủng lốp, chết máy; khoản đã chuyển; nhờ người khác lái thay), không gần mục nào và không phải câu hỏi “có … không” nhận K-G01. Model từ chối làm hộ cho một câu hỏi không nhờ ai làm gì thì câu từ chối đó không giữ.
- Khi khách ghi hai ngày đầy đủ mà model soạn ngày khác hẳn (đảo ngày và tháng), backend dùng hai ngày khách ghi.
- Trích dẫn phải là mục đã cấp cho model; câu trả lời không có trích dẫn hợp lệ được thay bằng câu “chưa có thông tin” đã duyệt.
- Câu từ chối đã duyệt luôn có `intent` `OUT_OF_SCOPE` và không kèm nguồn; câu “chưa có thông tin” cũng không kèm nguồn.
- Câu ngoài phạm vi dùng đúng câu từ chối đã duyệt; câu thuộc lĩnh vực thuê xe mà kho không có thông tin (kể cả câu về quy định, chính sách, phí hoặc điều kiện hủy) nhận câu “chưa có thông tin” thay vì từ chối.
- Ở lượt tìm xe, câu do backend soạn; số tiền là ngân sách khách nêu hoặc giá/ước tính có căn cứ từ dữ liệu backend. Giá, phí và lịch xe chỉ lấy từ hệ thống.
- Tin nhắn có dấu hiệu chèn lệnh mà không có mục liên quan được trả lời bằng câu từ chối, không gọi model; trả lời không có trích dẫn cho tin nhắn như vậy cũng bị thay bằng câu từ chối.
- Lịch sử do trình duyệt gửi lên không được tin là lời trợ lý thật: lượt (kể cả vai `assistant`) có dấu hiệu đổi hướng dẫn bị bỏ khỏi yêu cầu gửi model. Chữ của model lặp lại một đoạn hướng dẫn hệ thống bị thay bằng câu từ chối. Các dấu hiệu này là lớp bảo vệ bổ sung, không bảo đảm nhận ra mọi cách chèn lệnh.
- Hotline mẫu luôn được ghi rõ là số mẫu.

## Lỗi và hạn mức

Theo [hạn mức hằng ngày](ai-assistant.md#hạn-mức-câu-hỏi-ai-mỗi-ngày), một câu chỉ trừ lượt khi backend đã có câu trả lời hoàn chỉnh cho nó (model trả lời, hậu kiểm và tìm xe xong). Lỗi phía backend sau khi model trả lời (ví dụ bước tìm xe lỗi) hoàn lại lượt. Khách tự đóng, tải lại hoặc đăng xuất khi backend vẫn hoàn tất câu trả lời thì lượt vẫn bị trừ. Không trừ lượt: 400, 401, 403, 503 (tắt hoặc lỗi provider), 429 khi trợ lý đang bận (không có `code`), hết thời gian chờ, và câu backend tự trả lời không cần model. Hết lượt thì câu cần model trả 429 `code: "AI_DAILY_LIMIT"`, không gọi model; câu backend tự trả lời (kể cả bấm mục kiến thức qua `choice`) vẫn được trả lời. Số lượt còn lại (`quota.remaining`) đã trừ cả câu đang được trả lời; hạn mức giữ trong bộ nhớ của một backend nên khởi động lại thì đếm lại, và nhiều backend sẽ đếm riêng.

## Đo thời gian

Mỗi câu chat ghi một dòng log `ai_chat_timing`: kết quả (`intent` hoặc mã lỗi), có gọi model hay backend tự trả lời, thời gian truy xuất, đọc danh mục chi nhánh (một lần mỗi câu), gọi model, tìm xe và tổng. Số liệu riêng của Ollama (thời gian nạp model, token) đã bỏ cùng Qwen ngày 05/12/2026. Dòng log chỉ có thời lượng và số đếm, không có câu hỏi, câu trả lời, tiêu chí hay tài khoản. Bản chạy đánh giá live ghi các số này vào từng lượt và `scripts/ai/evaluation/chat_timing_summary.py` tóm tắt p50/p95 theo loại câu, tách lượt model đang nạp (cold).

Trace chẩn đoán (chỉ dùng khi đánh giá):
- Bật bằng `app.ai-chat-trace-enabled=true`, mặc định tắt. `AiChatEvaluationIT` bật cờ này và ghi `trace` cạnh `timing` cho từng lượt.
- Chỉ câu được trả lời (HTTP 200) mới có trace; câu bị chặn (400) hay lỗi chỉ có `timing`.
- Mỗi trace ghi:
  - các ID đoạn kiến thức đã đưa vào prompt;
  - intent và ID mà model tự trả, trước khi backend kiểm tra;
  - tên các guard đã đổi kết quả;
  - kết quả bước kiểm tra ngắn (`confirm`: `CONFIRMED`, `REJECTED` hoặc `UNAVAILABLE:<nguyên nhân>`; rỗng khi không chạy) — cũng có trong dòng log `ai_chat_timing` dưới dạng `confirm=`;
  - câu được hỏi là cả tin nhắn (`full`) hay chỉ câu đầu (`part1`).
- Mục đích: phân biệt lỗi do truy xuất, do model chọn câu trả lời, hay do bước hậu kiểm.
- Ràng buộc dữ liệu:
  - trace chỉ nằm trong bộ nhớ (200 bản gần nhất) và không được ghi log;
  - trace không chứa câu hỏi, câu trả lời hay tài khoản;
  - ID do model trả mà không đúng dạng mã kiến thức được ghi là `INVALID`.

## Thống kê câu chưa trả lời được (Admin)

`GET /api/v1/admin/ai/chat-gaps` (chỉ ADMIN; USER/STAFF 403, chưa đăng nhập 401) trả số đếm theo ngày Việt Nam, mới nhất trước:

```json
{ "since": "2026-11-16T01:00:00Z",
  "days": [{ "date": "2026-11-16", "questions": 12, "answered": 7, "chosen": 1, "noInformation": 2, "outOfScope": 1,
             "askedBack": 1, "askedBackNoMainIdea": 1, "askedBackAmbiguous": 0, "multiQuestion": 1,
             "suggestedEntries": { "K-D03": 2, "K-D06": 1 } }] }
```

- Mỗi câu trả lời thành công (HTTP 200) tính vào `questions` và đúng một nhóm: `answered` (có nguồn, tìm xe, hỏi thiếu tiêu chí), `chosen` (bấm gợi ý/câu còn lại), `noInformation` (câu “chưa có thông tin”), `outOfScope` (câu từ chối), `askedBack` (hỏi lại; tách lời chào/không ý chính và câu mơ hồ). `multiQuestion` đếm tin nhắn có nhiều câu hỏi. `suggestedEntries` đếm số lần mỗi mục kiến thức được gợi ý kèm câu “chưa có thông tin” — gợi ý mục nào cần thêm câu hỏi mẫu.
- Câu bị từ chối nhập (400), hết lượt, provider bận/lỗi, quá thời gian không được tính.
- Chỉ lưu số đếm và ID mục kiến thức; **không lưu câu hỏi, câu trả lời, tài khoản hay thời điểm từng câu**. Giữ trong bộ nhớ 7 ngày lịch gần nhất theo giờ Việt Nam (hôm nay và 6 ngày trước, kể cả ngày không có câu hỏi; ngày cũ hơn bị loại cả khi chỉ đọc), không ghi DB; khởi động lại backend thì đếm lại từ 0 (`since` là thời điểm bắt đầu đếm). Chưa có màn hình Admin cho số liệu này.
