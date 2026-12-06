# Gợi ý lộ trình theo chuyến thuê

Chức năng gợi ý tuyến ô tô giữa chi nhánh nhận và chi nhánh trả, kèm các địa điểm tham quan trong danh mục nằm gần tuyến. Kết quả chỉ là gợi ý: không lưu itinerary, không đổi đơn thuê, khách có thể không đi theo.

## Endpoint

`POST /api/v1/ai/trip-routes/suggest`, chỉ USER đã xác thực email (USER chưa xác thực nhận 403 `EMAIL_NOT_VERIFIED`; Staff/Admin nhận 403; chưa đăng nhập nhận 401).

Đầu vào, chọn một trong hai cách (trộn hai cách → 400):

- `{ "bookingId": "...", "stopIds": [] }`: dùng chi nhánh nhận/trả và ngày nhận (giờ Việt Nam) của đơn **của chính khách**. Đơn của người khác hoặc không tồn tại → 404.
- `{ "pickupBranchId": "dn", "returnBranchId": "hn", "date": "2026-12-19", "stopIds": [] }`: hai chi nhánh đang hoạt động và một ngày. Chi nhánh tạm ngừng → 409.

`stopIds` tối đa 6, không trùng, và phải nằm trong danh sách điểm gợi ý của chính lần tính đó; điểm ngoài hành lang hoặc không ACTIVE → 400.

Chi nhánh chưa có tọa độ → 409 "chưa có tọa độ". Tọa độ do Admin nhập (mục dưới), không tự đặt.

## Cách tính

- **Khác chi nhánh (`mode: ONE_WAY`)**: OSRM tính tuyến chính A→B kèm đường vẽ (GeoJSON, `overview=simplified`). Địa điểm ACTIVE có khoảng cách tới đường vẽ ≤ `app.trip-route.corridor-km` (mặc định 5 km, cho phép 0–50) được gợi ý, xếp theo vị trí dọc tuyến, tối đa 10 điểm. Quãng đi vòng của mỗi điểm = tuyến A→điểm→B trừ tuyến chính, đều do OSRM tính.
- **Cùng chi nhánh (`mode: LOOP`)**: không có tuyến giữa hai điểm; gợi ý các địa điểm trong `app.trip-route.loop-radius-km` (mặc định 15 km, 0–100) quanh chi nhánh, gần nhất trước; số liệu của mỗi điểm là đi và về (A→điểm→A).
- **Chọn điểm ghé**: backend sắp các điểm đã chọn theo thứ tự gợi ý (không theo thứ tự bấm), tính lại tuyến A→điểm…→B qua OSRM, trả tổng quãng/thời gian và đường vẽ mới.
- **Giờ mở cửa** (`hoursOnDate`) lấy từ metadata giờ mở cửa của địa điểm cho ngày đi (ngày ngoại lệ ưu tiên lịch tuần); `CLOSED` được hiển thị "Đóng cửa ngày này".

## Kết quả

`status` là `VERIFIED`, `NO_ROUTE` hoặc `UNAVAILABLE` theo contract routing hiện có. Khi tuyến chính không VERIFIED: không có điểm gợi ý, đường vẽ, quãng/thời gian hay link — không bịa tuyến, không dùng đường chim bay. Một điểm có `detourStatus` khác VERIFIED thì quãng đi vòng là `null` và không chọn được.

`googleMapsUrl` do backend dựng từ tọa độ đã lưu: `https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=lat,lon&destination=lat,lon&waypoints=lat,lon|lat,lon` (mã hóa URL, 7 chữ số thập phân). Đây là link công khai, không dùng API key. Tuyến vòng chưa chọn điểm thì không có link.

## Tọa độ chi nhánh (Admin)

- `GET /api/v1/admin/branch-coordinates`: tọa độ mọi chi nhánh (`null` khi chưa nhập).
- `PUT /api/v1/admin/branches/{id}/coordinates` với `{ latitude, longitude, expectedVersion }`: nhập cả hai hoặc để trống cả hai; vĩ độ −90..90, kinh độ −180..180, tối đa 7 chữ số thập phân; sai phiên bản → 409.

Migration V20 thêm hai cột `branches.latitude/longitude` (DECIMAL(10,7), cho phép null) và ràng buộc CHECK "cả hai hoặc không". Không thêm bảng (vẫn 30 bảng).

## Giao diện

Mục "Gợi ý lộ trình" ở trang chi tiết đơn của khách (đơn PENDING/CONFIRMED/IN_PROGRESS) và ở trang lập hành trình (khách tự chọn hai chi nhánh và ngày). Hiển thị tuyến chính, danh sách điểm ghé có checkbox, quãng/thời gian đi vòng, giờ mở cửa, nút "Mở trên Google Maps" và sơ đồ SVG vẽ đường OSRM cùng các điểm (kèm link xem khu vực trên OpenStreetMap). Frontend chưa có thư viện bản đồ nền; muốn có lớp bản đồ OpenStreetMap trong trang cần quyết định thêm dependency (ví dụ Leaflet).

Trang quản lý chi nhánh của Admin có form nhập tọa độ cho từng chi nhánh.

## Giới hạn dữ liệu và vùng

- Đồ thị OSRM cục bộ phủ khung 107.4–108.8°E, 15.4–16.7°N (Đà Nẵng, Hội An, Huế). Điểm ngoài khung trả `NO_ROUTE`/`UNAVAILABLE`.
- Mã nguồn không seed địa điểm hay tọa độ chi nhánh. Bộ địa điểm thử `scripts/ai/locations-pilot.json` có 8 điểm ở Đà Nẵng–Hội An, không có điểm ở Huế. Địa điểm Huế, tọa độ, giờ mở cửa và giá vé phải là dữ liệu thật, do Admin nhập qua danh mục địa điểm. Khi danh mục chưa có điểm gần tuyến Đà Nẵng–Huế, tuyến vẫn được tính nhưng danh sách điểm ghé trống.
- Bật bằng `AI_ROUTING_ENABLED` (mặc định tắt → 503 "Tính năng xem tuyến chưa được bật."). Dùng chung giới hạn OSRM hai lời gọi đồng thời; quá giới hạn → 429.

## Kiểm chứng trên trình duyệt

Proof desktop trên đồ thị OSRM khu vực, MySQL fixture và JAR thật: `python scripts/coordination/ai3/run-routing-proof.py ... --browser-script scripts/operations/verify-trip-route.cjs`. Script tạo dữ liệu thử chỉ trong schema fixture (chi nhánh "Huế · thử", tọa độ nhập qua form Admin, địa điểm SYNTHETIC đặt trên đường OSRM trả về), không phải dữ liệu catalog thật.
