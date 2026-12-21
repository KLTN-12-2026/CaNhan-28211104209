package com.carrental.modules.ai.recommendation;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.service.VehicleSearchService;
import com.carrental.security.Actor;
import com.carrental.security.VerifiedEmailGuard;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.carrental.modules.ai.recommendation.RecommendationModels.*;

@Service
public class RecommendationService {
    public static final String VERSION = "rules-2026-10-18-v1";
    private final VehicleSearchService search;
    private final Clock clock;
    private final boolean enabled;
    @org.springframework.beans.factory.annotation.Autowired private VerifiedEmailGuard emailVerification;
    public RecommendationService(VehicleSearchService search, Clock clock,
                                 @Value("${app.ai-recommendation-enabled:false}") boolean enabled) {
        this.search=search; this.clock=clock; this.enabled=enabled;
    }
    public Response recommend(Actor actor, Request request) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        if (!enabled) throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE,"Gợi ý xe chưa được bật.");
        if (request==null || request.requestId()==null || request.requestId().isBlank()
                || request.requestId().length()>64 || !request.requestId().matches("[A-Za-z0-9_-]+"))
            throw DomainException.bad("Mã yêu cầu không hợp lệ.");
        Criteria c=request.criteria();
        if(c==null) return response(request,"NEEDS_CLARIFICATION",List.of("criteria"),List.of(),clock.instant());
        if(c.passengers()!=null && (c.passengers()<1 || c.passengers()>9)
                || c.budgetVndTotal()!=null && (c.budgetVndTotal()<0 || c.budgetVndTotal()>9007199254740991L))
            throw DomainException.bad("Số người từ 1–9 gồm tài xế; ngân sách phải là số nguyên VND hợp lệ.");
        for(String id:Arrays.asList(c.pickupBranchId(),c.returnBranchId()))
            if(id!=null && (id.isBlank() || id.length()>36)) throw DomainException.bad("Chi nhánh không hợp lệ.");
        Preferences p=c.preferences();
        if(p!=null && (p.transmission()!=null && !Set.of("AUTO","MANUAL").contains(p.transmission())
                || p.amenityIds()!=null && (p.amenityIds().size()>20 || p.amenityIds().stream().anyMatch(id->id==null || id.isBlank() || id.length()>36)
                || new HashSet<>(p.amenityIds()).size()!=p.amenityIds().size())))
            throw DomainException.bad("Sở thích không hợp lệ.");
        List<String> missing=new ArrayList<>();
        if(c.pickupDate()==null)missing.add("pickupDate"); if(c.returnDate()==null)missing.add("returnDate");
        if(c.pickupBranchId()==null)missing.add("pickupBranchId"); if(c.returnBranchId()==null)missing.add("returnBranchId");
        if(c.passengers()==null)missing.add("passengers"); if(c.budgetVndTotal()==null)missing.add("budgetVndTotal");
        if(!missing.isEmpty())return response(request,"NEEDS_CLARIFICATION",missing,List.of(),clock.instant());
        var facts=search.search(new VehicleSearchService.Input(null,null,c.pickupBranchId(),c.returnBranchId(),
                c.budgetVndTotal(),c.passengers(),null,null,null,null,c.pickupDate(),c.returnDate()));
        var ranked=facts.items().stream().map(item->rank(c,item)).sorted(
                Comparator.comparingInt(Item::score).reversed().thenComparing(Item::vehicleId)).limit(20).toList();
        return response(request,ranked.isEmpty()?"NO_MATCH":"OK",List.of(),ranked,facts.checkedAt());
    }
    private Response response(Request r,String status,List<String> missing,List<Item> items,java.time.Instant at){
        return new Response(r.requestId(),status,VERSION,r.criteria(),List.copyOf(missing),items,at,
                List.of("Kết quả theo quy tắc, không giữ chỗ. Giá và lịch được kiểm tra lại khi đặt xe."));
    }

    /** Chat has optional people/budget; the standalone recommendation contract stays unchanged. */
    public Response recommendChat(Actor actor, Request request, boolean dailyBudget) {
        return recommendChat(actor, request, dailyBudget, null);
    }

    /**
     * RT-CHAT-MODEL-SEATS: as above, with the catalog model the customer asked for placed first before the results are
     * cut to twenty, so a free car of that model is never dropped for cheaper ones.
     */
    public Response recommendChat(Actor actor, Request request, boolean dailyBudget, String preferredModel) {
        return recommendChat(actor, request, dailyBudget, preferredModel, List.of());
    }

    /**
     * P8: as above, and cars carrying more of the wished amenity names come next (after the model asked for); a car
     * without them is never dropped. Each wished name a car carries adds the code QUALITY_MATCH:&lt;name&gt;.
     */
    public Response recommendChat(Actor actor, Request request, boolean dailyBudget, String preferredModel,
                                  List<String> wishedAmenities) {
        var wished = wishedAmenities == null ? List.<String>of() : wishedAmenities;
        requireChat(actor);
        var c = request.criteria();
        VehicleSearchService.Result available;
        try {
            available = chatSearch(c, c.pickupBranchId(), c.returnBranchId(), 0);
        } catch (DomainException e) {
            if (!e.getMessage().startsWith("Tuyến nhận/trả")) throw e;
            return chatResponse(request, List.of(), "Tuyến nhận → trả chưa mở."
                + alternative(c), clock.instant());
        }
        var seats = available.items().stream().filter(i -> c.passengers() == null || i.vehicle().seats() >= c.passengers()).toList();
        var matching = seats.stream().filter(i -> c.budgetVndTotal() == null
            || (dailyBudget ? i.vehicle().dailyPrice() : i.rentalTotal()) <= c.budgetVndTotal())
            .sorted(Comparator.<VehicleSearchService.Item>comparingInt(i -> i.vehicle().name().equals(preferredModel) ? 0 : 1)
                .thenComparingInt(i -> -carried(i, wished).size())
                .thenComparingLong(i -> c.budgetVndTotal() == null
                ? i.rentalTotal() : -(dailyBudget ? i.vehicle().dailyPrice() : i.rentalTotal()))
                .thenComparing(i -> c.preferences() != null && c.preferences().transmission() != null
                    && !c.preferences().transmission().equals(i.vehicle().transmission()))
                .thenComparing(i -> i.vehicle().id())).toList();
        String reason = "";
        if (available.items().isEmpty()) reason = "Không có xe trống trong khoảng ngày tại chi nhánh nhận.";
        else if (seats.isEmpty()) reason = "Xe trống không đủ chỗ cho " + c.passengers() + " người.";
        else if (matching.isEmpty()) {
            long minimum = seats.stream().mapToLong(i -> dailyBudget ? i.vehicle().dailyPrice() : i.rentalTotal()).min().orElseThrow();
            reason = "Có xe trống đủ chỗ nhưng vượt ngân sách; tiền thuê thấp nhất hiện có là "
                + money(minimum) + (dailyBudget ? "/ngày." : " cho cả chuyến (chưa gồm phí tuyến).");
        }
        var items = matching.stream().limit(20).map(i -> {
            var v = i.vehicle();
            var codes = new ArrayList<String>();
            if (c.passengers() != null) codes.add("ENOUGH_SEATS");
            if (c.budgetVndTotal() != null) codes.add(dailyBudget ? "WITHIN_DAILY_BUDGET" : "WITHIN_TOTAL_BUDGET");
            if (c.preferences() != null && v.transmission().equals(c.preferences().transmission())) codes.add("TRANSMISSION_MATCH");
            carried(i, wished).forEach(name -> codes.add("QUALITY_MATCH:" + name));
            return new Item(v.id(), v.name(), v.seats(), v.transmission(), i.rentalDays(), i.rentalTotal(),
                i.oneWayFee(), i.total(), 0, List.copyOf(codes));
        }).toList();
        return chatResponse(request, items, items.isEmpty() ? reason + alternative(c) : "", available.checkedAt());
    }

    /** The wished amenity names this car carries, in the wished order. */
    private static List<String> carried(VehicleSearchService.Item i, List<String> wished) {
        if (wished.isEmpty() || i.vehicle().amenities() == null) return List.of();
        var names = i.vehicle().amenities().stream().map(a -> a.name()).toList();
        return wished.stream().filter(names::contains).toList();
    }

    public record CatalogPrice(String vehicleId, String vehicleName, int seats, String transmission,
                               long dailyPrice, long affordableDays) {}

    public List<CatalogPrice> chatCatalog(Actor actor, long budget, boolean daily, Integer people) {
        return chatCatalog(actor, budget, daily, people, null);
    }

    /**
     * DEMO-W5 (07/12/2026): with the pickup branch known, only the cars now at that branch are priced, so a customer
     * picking up in Da Nang is not shown a car standing in Ho Chi Minh City. Null keeps the whole active catalog.
     */
    public List<CatalogPrice> chatCatalog(Actor actor, long budget, boolean daily, Integer people, String pickupBranchId) {
        requireChat(actor);
        // A model with several physical vehicles is shown once at each actual price.
        var distinct = new LinkedHashMap<String, CatalogPrice>();
        search.activeCatalog().stream().filter(v -> (people == null || v.seats() >= people) && v.dailyPrice() <= budget
                && (pickupBranchId == null || pickupBranchId.equals(v.currentBranchId())))
            .sorted(Comparator.comparingLong(com.carrental.modules.vehicle.service.VehicleService.View::dailyPrice).reversed()
                .thenComparing(com.carrental.modules.vehicle.service.VehicleService.View::id))
            .forEach(v -> distinct.putIfAbsent(v.name() + "\u0000" + v.dailyPrice(),
                new CatalogPrice(v.id(), v.name(), v.seats(), v.transmission(), v.dailyPrice(), daily ? 1 : budget / v.dailyPrice())));
        return distinct.values().stream().limit(3).toList();
    }

    /** RT-CHAT-MODEL-SEATS: an active catalog vehicle as the chat may name it (public facts only). */
    public record CatalogModel(String vehicleId, String name, String categoryId, int seats, String transmission,
                               long dailyPrice) {}

    /** The active catalog as chat models, for reading a model name in a message; no calendar is checked. */
    public static List<CatalogModel> catalogModels(List<com.carrental.modules.vehicle.service.VehicleService.View> active) {
        return active.stream()
            .map(v -> new CatalogModel(v.id(), v.name(), v.categoryId(), v.seats(), v.transmission(), v.dailyPrice()))
            .sorted(Comparator.comparing(CatalogModel::vehicleId)).toList();
    }

    /**
     * RT-CHAT-MODEL-SEATS: every vehicle free for the trip, whatever the party size and budget, most seats first, then the
     * lowest rental. Used to say which cars a group larger than one car could take. A closed route gives none.
     */
    public List<Item> chatAvailable(Actor actor, Request request) {
        requireChat(actor);
        var c = request.criteria();
        try {
            return chatSearch(c, c.pickupBranchId(), c.returnBranchId(), 0).items().stream()
                .sorted(Comparator.<VehicleSearchService.Item>comparingInt(i -> -i.vehicle().seats())
                    .thenComparingLong(VehicleSearchService.Item::rentalTotal).thenComparing(i -> i.vehicle().id()))
                .map(i -> new Item(i.vehicle().id(), i.vehicle().name(), i.vehicle().seats(), i.vehicle().transmission(),
                    i.rentalDays(), i.rentalTotal(), i.oneWayFee(), i.total(), 0, List.of()))
                .toList();
        } catch (DomainException e) {
            if (!e.getMessage().startsWith("Tuyến nhận/trả")) throw e;
            return List.of();
        }
    }

    private void requireChat(Actor actor) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        if (!enabled) throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Gợi ý xe chưa được bật.");
    }

    private VehicleSearchService.Result chatSearch(Criteria c, String pickup, String destination, int shift) {
        return search.search(new VehicleSearchService.Input(null, null, pickup, destination, null, null,
            null, null, null, null, c.pickupDate().plusDays(shift), c.returnDate().plusDays(shift)));
    }

    /** At most three subsequent days, same route; never claims an unchecked alternative. */
    private String alternative(Criteria c) {
        for (int shift = 1; shift <= 3; shift++) {
            try {
                var next = chatSearch(c, c.pickupBranchId(), c.returnBranchId(), shift);
                var item = next.items().stream().filter(i -> c.passengers() == null || i.vehicle().seats() >= c.passengers()).findFirst();
                if (item.isPresent()) return " Gợi ý đã kiểm lịch: " + item.get().vehicle().name() + ", nhận "
                    + c.pickupDate().plusDays(shift) + ", trả " + c.returnDate().plusDays(shift)
                    + ", tiền thuê " + money(item.get().rentalTotal()) + "; chưa gồm phí tuyến, chưa giữ chỗ.";
            } catch (DomainException e) {
                if (!e.getMessage().startsWith("Tuyến nhận/trả")) throw e;
                // Closed route: a same-branch route is an explicitly labelled alternative.
                try {
                    var same = chatSearch(c, c.pickupBranchId(), c.pickupBranchId(), 0);
                    var item = same.items().stream().filter(i -> c.passengers() == null || i.vehicle().seats() >= c.passengers()).findFirst();
                    if (item.isPresent()) return " Có xe đủ chỗ trong cùng ngày nếu nhận và trả tại chi nhánh nhận; "
                        + item.get().vehicle().name() + ", tiền thuê " + money(item.get().rentalTotal())
                        + "; chưa gồm phí tuyến, chưa giữ chỗ.";
                } catch (DomainException sameRoute) {
                    if (!sameRoute.getMessage().startsWith("Tuyến nhận/trả")) throw sameRoute;
                }
                return " Chưa tìm được phương án thay thế tại chi nhánh nhận.";
            }
        }
        return " Chưa tìm được xe đủ chỗ trên cùng tuyến trong 3 ngày tiếp theo.";
    }

    private Response chatResponse(Request r, List<Item> items, String reason, java.time.Instant at) {
        return new Response(r.requestId(), items.isEmpty() ? "NO_MATCH" : "OK", VERSION, r.criteria(),
            List.of(), items, at, reason.isEmpty() ? List.of() : List.of(reason));
    }

    public static String money(long value) { return String.format(Locale.forLanguageTag("vi-VN"), "%,d đ", value); }
    static Item rank(Criteria c,VehicleSearchService.Item item){
        var v=item.vehicle();var p=c.preferences();List<String> reasons=new ArrayList<>();
        reasons.add("WITHIN_TOTAL_BUDGET"); reasons.add("ENOUGH_SEATS");
        int wanted=0,matched=0;
        if(p!=null && p.transmission()!=null){wanted++;if(p.transmission().equals(v.transmission())){matched++;reasons.add("TRANSMISSION_MATCH");}}
        if(p!=null && p.amenityIds()!=null)for(String id:p.amenityIds()){
            wanted++;if(v.amenities().stream().anyMatch(a->a.id().equals(id))){matched++;reasons.add("AMENITY_MATCH:"+id);}
        }
        double budget=c.budgetVndTotal()==0 ? 1 : 1-(double)item.total()/c.budgetVndTotal();
        int score=(int)Math.round(40*budget+25*(double)c.passengers()/v.seats()+35*(wanted==0?1:(double)matched/wanted));
        return new Item(v.id(),v.name(),v.seats(),v.transmission(),item.rentalDays(),item.rentalTotal(),
                item.oneWayFee(),item.total(),score,List.copyOf(reasons));
    }
}
