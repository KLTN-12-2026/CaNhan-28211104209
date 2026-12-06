# Gợi ý lộ trình theo chuyến thuê

Chức năng gợi ý tuyến ô tô giữa chi nhánh nhận và chi nhánh trả, kèm các địa điểm tham quan trong danh mục nằm gần tuyến, giờ mở cửa cả tuần của từng điểm và giờ đến dự kiến. Kết quả chỉ là gợi ý: không lưu itinerary, không đổi đơn thuê, khách có thể không đi theo.

## Endpoint

`POST /api/v1/ai/trip-routes/suggest`, chỉ USER đã xác thực email (USER chưa xác thực nhận 403 `EMAIL_NOT_VERIFIED`; Staff/Admin nhận 403; chưa đăng nhập nhận 401).

Đầu vào, chọn một trong hai cách (trộn hai cách → 400):

- `{ "bookingId": "...", "departureTime": "09:00", "stopIds": [] }`: dùng chi nhánh nhận/trả và ngày nhận xe (giờ Việt Nam) của đơn **của chính khách**. Đơn chỉ lưu ngày nhận, không lưu giờ, nên giờ khởi hành `HH:mm` do khách nhập (tùy chọn); hệ thống không tự đặt giờ. Đơn của người khác hoặc không tồn tại → 404.
- `{ "pickupBranchId": "dn", "returnBranchId": "hn", "date": "2026-12-19", "departureTime": "08:00", "stopIds": [] }`: hai chi nhánh đang hoạt động, một ngày và giờ khởi hành `HH:mm` tùy chọn. Giờ sai định dạng → 400 ở cả hai cách. Chi nhánh tạm ngừng → 409.

`stopIds` tối đa 6, không trùng, và phải nằm trong danh sách điểm gợi ý của chính lần tính đó; điểm ngoài hành lang hoặc không ACTIVE → 400.

Chi nhánh chưa có tọa độ → 409 "chưa có tọa độ". Tọa độ do Admin nhập (mục dưới), không tự đặt.

## Cách tính

- **Khác chi nhánh (`mode: ONE_WAY`)**: OSRM tính tuyến chính A→B kèm đường vẽ (GeoJSON, `overview=simplified`). Địa điểm ACTIVE có khoảng cách tới đường vẽ ≤ `app.trip-route.corridor-km` (mặc định 5 km, cho phép 0–50) được gợi ý, xếp theo vị trí dọc tuyến, tối đa 10 điểm. Quãng đi vòng của mỗi điểm = tuyến A→điểm→B trừ tuyến chính, đều do OSRM tính.
- **Cùng chi nhánh (`mode: LOOP`)**: không có tuyến giữa hai điểm; gợi ý các địa điểm trong `app.trip-route.loop-radius-km` (mặc định 15 km, 0–100) quanh chi nhánh, gần nhất trước; số liệu của mỗi điểm là đi và về (A→điểm→A).
- **Chọn điểm ghé**: backend sắp các điểm đã chọn theo thứ tự gợi ý (không theo thứ tự bấm), tính lại tuyến A→điểm…→B qua OSRM, trả tổng quãng/thời gian và đường vẽ mới.
- **Giờ mở cửa** (`hoursOnDate`) lấy từ metadata giờ mở cửa của địa điểm cho ngày đi (ngày ngoại lệ ưu tiên lịch tuần); `CLOSED` được hiển thị "Đóng cửa ngày này". `weeklyHours` là lịch tuần Thứ 2 → Chủ nhật (ngày chưa khai báo là `UNKNOWN`; `null` khi địa điểm chưa có metadata), kèm `hoursEvidence` (nguồn, ngày kiểm chứng) và `visitMinutes` (thời lượng tham quan ước tính của quản trị). Giờ mở cửa chỉ lấy từ dữ liệu Admin nhập, không lấy từ Google.
- **Giờ đến dự kiến** (khi có giờ khởi hành): `arrival` của mỗi điểm là giờ đến nếu đi thẳng từ chi nhánh nhận, bằng giờ khởi hành cộng chặng OSRM đầu tiên của tuyến chi nhánh nhận → điểm (làm tròn lên phút). `availability` lúc đến là `OPEN`, `OPENS_LATER` (kèm `opensAt`, giờ mở kế tiếp trong ngày), `CLOSED` hoặc `UNKNOWN`. Khoảng mở qua đêm của hôm trước được tính; ngày chưa xác minh là `UNKNOWN`, không bao giờ coi là đang mở. Điểm có `detourStatus` khác VERIFIED thì `arrival` là `null`.
- **Lịch dự kiến khi đã chọn điểm ghé**: `schedule` theo thứ tự tuyến, mỗi điểm có `arrival`, `visitMinutes` và `leave`; giờ = các chặng OSRM của tuyến qua điểm đã chọn + thời lượng tham quan ước tính. Không tự chờ mở cửa, không tính nghỉ hay giao thông. Điểm thiếu thời lượng thì `leave` và các mốc sau là `null`, `scheduleNote` giải thích. `destinationArrival` là giờ tới chi nhánh trả (hoặc về chi nhánh với tuyến vòng); `departure` là giờ khởi hành. Không có giờ khởi hành thì không có `arrival`/`schedule`.

## Kết quả

`status` là `VERIFIED`, `NO_ROUTE` hoặc `UNAVAILABLE` theo contract routing hiện có. Khi tuyến chính không VERIFIED: không có điểm gợi ý, đường vẽ, quãng/thời gian hay link — không bịa tuyến, không dùng đường chim bay. Một điểm có `detourStatus` khác VERIFIED thì quãng đi vòng là `null` và không chọn được.

`googleMapsUrl` do backend dựng từ tọa độ đã lưu: `https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=lat,lon&destination=lat,lon&waypoints=lat,lon|lat,lon` (mã hóa URL, 7 chữ số thập phân). Đây là link công khai, không dùng API key. Tuyến vòng chưa chọn điểm thì không có link.

## Tọa độ chi nhánh (Admin)

- `GET /api/v1/admin/branch-coordinates`: tọa độ mọi chi nhánh (`null` khi chưa nhập).
- `PUT /api/v1/admin/branches/{id}/coordinates` với `{ latitude, longitude, expectedVersion }`: nhập cả hai hoặc để trống cả hai; vĩ độ −90..90, kinh độ −180..180, tối đa 7 chữ số thập phân; sai phiên bản → 409.

Migration V20 thêm hai cột `branches.latitude/longitude` (DECIMAL(10,7), cho phép null) và ràng buộc CHECK "cả hai hoặc không". Không thêm bảng (vẫn 30 bảng).

## Giao diện

Mục "Gợi ý lộ trình" nằm ở tab "Lộ trình chuyến đi" của trang chi tiết đơn của khách (đơn PENDING/CONFIRMED/IN_PROGRESS; tab "Thông tin đơn thuê" mở trước, trừ khi địa chỉ có `?tab=route`; trong danh sách "Đơn thuê của tôi", mỗi đơn này có thứ tự tiền thuê, nút "Chi tiết", nút "Lộ trình chuyến đi" mở thẳng tab đó — danh sách không gọi OSRM, chỉ tab lộ trình mới tính tuyến; có ô giờ khởi hành ngày nhận xe không bắt buộc) và tab "Lộ trình chuyến đi" của trang lập hành trình (tab "Kế hoạch tham quan" mở trước; khách tự chọn hai chi nhánh, ngày và giờ khởi hành không bắt buộc). Hiển thị tuyến chính, danh sách điểm ghé có checkbox, quãng/thời gian đi vòng, giờ mở cửa ngày đi, giờ đến dự kiến và trạng thái lúc đến, "Giờ mở cửa cả tuần" (Thứ 7, Chủ nhật được làm nổi bật; ngày đi có lịch ngoại lệ được ghi rõ; nguồn và ngày kiểm chứng), lịch dự kiến các điểm đã chọn, nút "Mở trên Google Maps" và sơ đồ SVG vẽ đường OSRM cùng các điểm (kèm link xem khu vực trên OpenStreetMap).

**Bản đồ Google nhúng** (chủ dự án chọn 03/12/2026): khi build frontend có `VITE_GOOGLE_MAPS_EMBED_KEY`, mục hiển thị iframe Maps Embed API chế độ `directions` (`origin` = chi nhánh nhận, `destination` = chi nhánh trả, `waypoints` = điểm đã chọn theo thứ tự backend trả, `mode=driving`; tuyến vòng chưa chọn điểm dùng chế độ `view` quanh chi nhánh). Maps Embed API miễn phí nhưng cần khóa; khóa nằm trong trang nên phải giới hạn HTTP referrer và chỉ bật Maps Embed API. Không có khóa thì không hiện iframe. Google tự tính đường đi (có thể theo giao thông lúc xem), nên đường trên bản đồ nhúng có thể khác tuyến OSRM; số km, phút, điểm gợi ý và giờ đến của KDrive vẫn theo OSRM, giao diện ghi rõ điều này. Backend không gọi Google.

Liên kết Google Maps mở trên trình duyệt điện thoại chỉ nhận tối đa 3 điểm ghé; khi chọn hơn 3 điểm, giao diện nhắc mở trên máy tính để xem đủ (bản đồ nhúng nhận tới 20 điểm).

Trang quản lý chi nhánh của Admin có form nhập tọa độ cho từng chi nhánh.

## Giới hạn dữ liệu và vùng

- Đồ thị OSRM cục bộ phủ khung 107.4–108.8°E, 15.4–16.7°N (Đà Nẵng, Hội An, Huế). Điểm ngoài khung trả `NO_ROUTE`/`UNAVAILABLE`.
- Mã nguồn không seed địa điểm hay tọa độ chi nhánh. Bộ địa điểm thử `scripts/ai/locations-pilot.json` có 8 điểm ở Đà Nẵng–Hội An, không có điểm ở Huế. Địa điểm Huế, tọa độ, giờ mở cửa và giá vé phải là dữ liệu thật, do Admin nhập qua danh mục địa điểm. Khi danh mục chưa có điểm gần tuyến Đà Nẵng–Huế, tuyến vẫn được tính nhưng danh sách điểm ghé trống.
- Bật bằng `AI_ROUTING_ENABLED` (mặc định tắt → 503 "Tính năng xem tuyến chưa được bật."). Dùng chung giới hạn OSRM hai lời gọi đồng thời; quá giới hạn → 429.

## Kiểm chứng trên trình duyệt

Proof desktop trên đồ thị OSRM khu vực, MySQL fixture và JAR thật: `python scripts/coordination/ai3/run-routing-proof.py ... --browser-script scripts/operations/verify-trip-route.cjs`. Script tạo dữ liệu thử chỉ trong schema fixture (chi nhánh "Huế · thử", tọa độ nhập qua form Admin, địa điểm SYNTHETIC đặt trên đường OSRM trả về), không phải dữ liệu catalog thật.
