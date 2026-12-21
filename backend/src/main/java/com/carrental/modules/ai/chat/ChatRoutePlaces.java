package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.routing.TripRouteService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * P7b (VD-01 step 2): a sightseeing question "từ <chi nhánh A> đến <chi nhánh B>" is answered with the catalog places
 * near that driving route, without the model. The two ends must each name exactly one ACTIVE branch, and differ;
 * anything else keeps the approved guide (K-D07).
 */
final class ChatRoutePlaces {
    /** The places list as sent to the client; {@code places} is empty unless {@code status} is VERIFIED. */
    public record View(String status, String pickupBranchId, String pickupName, String returnBranchId, String returnName,
                       double corridorKm, List<Place> places, String attribution) {}
    public record Place(String locationId, String name, String categoryName, double detourKm) {}
    record Ends(String pickupId, String returnId) {}

    private static final Pattern FROM_TO = Pattern.compile("\\btu\\b(.+?)\\b(?:den|toi|sang|ra|vao)\\b(.+)$");

    private ChatRoutePlaces() {}

    /** The two branches of "từ A đến B" in the message, or null when either end is not exactly one ACTIVE branch. */
    static Ends ends(String message, List<RentalBranchCatalog.Item> active, CriteriaResolver resolver) {
        String folded = ChatService.fold(message).replaceAll("[^a-z0-9]+", " ").strip();
        var m = FROM_TO.matcher(folded);
        if (!m.find()) return null;
        var from = resolver.mentioned(m.group(1), active).candidates();
        var to = resolver.mentioned(m.group(2), active).candidates();
        if (from.size() != 1 || to.size() != 1 || from.get(0).id().equals(to.get(0).id())) return null;
        return new Ends(from.get(0).id(), to.get(0).id());
    }

    static View view(TripRouteService.AlongRoute route) {
        return new View(route.status().name(), route.pickup().branchId(), route.pickup().name(), route.destination().branchId(),
            route.destination().name(), route.corridorKm(),
            route.places().stream().map(p -> new Place(p.locationId(), p.name(), p.categoryName(), km(p.detourMeters()))).toList(),
            route.attribution());
    }

    static String reply(View v) {
        String trip = v.pickupName() + " → " + v.returnName();
        String open = " Bạn bấm \"Mở lộ trình chuyến đi\" để xem bản đồ tuyến, chọn điểm ghé và giờ mở cửa.";
        if ("NO_ROUTE".equals(v.status()))
            return "Bản đồ định tuyến không tìm được đường lái xe cho tuyến " + trip + ", nên mình chưa liệt kê được điểm dọc tuyến.";
        if (!"VERIFIED".equals(v.status()))
            return "Dịch vụ định tuyến chưa phản hồi lúc này, nên mình chưa liệt kê được điểm dọc tuyến " + trip
                + ". Bạn thử lại sau; nếu có đơn chờ xác nhận, đã xác nhận hoặc đang thuê, bạn mở tab \"Lộ trình chuyến đi\" của đơn.";
        if (v.places().isEmpty())
            return "Danh mục KDrive chưa có điểm tham quan nào trong " + number(v.corridorKm()) + " km quanh tuyến " + trip + "." + open;
        var text = new StringBuilder("Các điểm trong danh mục KDrive gần tuyến ").append(trip).append(", theo thứ tự dọc tuyến:");
        int i = 1;
        for (var p : v.places())
            text.append("\n").append(i++).append(". ").append(p.name()).append(" (").append(p.categoryName())
                .append(") — đi vòng thêm khoảng ").append(number(p.detourKm())).append(" km");
        return text.append("\nQuãng đi vòng là ước tính lái xe của OSRM.").append(open).toString();
    }

    private static double km(double meters) { return Math.round(meters / 100.0) / 10.0; }

    private static String number(double km) {
        return km == Math.rint(km) ? Long.toString((long) km) : String.format(Locale.ROOT, "%.1f", km).replace('.', ',');
    }
}
