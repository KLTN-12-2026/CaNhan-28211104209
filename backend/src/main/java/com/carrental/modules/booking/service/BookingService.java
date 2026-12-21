package com.carrental.modules.booking.service;

import com.carrental.modules.booking.entity.Booking;
import com.carrental.modules.booking.repository.BookingRepository;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.modules.vehicle.entity.Vehicle;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.user.service.*;
import com.carrental.security.VerifiedEmailGuard;
import com.carrental.security.Actor;
import com.carrental.exception.ActiveBookingOverlapException;
import com.carrental.exception.DomainException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BookingService {
    private final BookingRepository repo;
    private final VehicleService vehicles;
    private final BranchService branches;
    @org.springframework.beans.factory.annotation.Value("${app.deposit-enabled:false}") private boolean depositEnabled;
    @org.springframework.beans.factory.annotation.Value("${app.deposit-method:VNPAY_SANDBOX}") private String depositMethod;
    // RT-QRREAL (03/12/2026): the account the QR deposit is paid to, from configuration only (values stay outside Git).
    @org.springframework.beans.factory.annotation.Value("${app.deposit-receiver-name:}") private String receiverName;
    @org.springframework.beans.factory.annotation.Value("${app.deposit-receiver-bank:}") private String receiverBank;
    @org.springframework.beans.factory.annotation.Value("${app.deposit-receiver-account:}") private String receiverAccount;
    @org.springframework.beans.factory.annotation.Value("${app.return-policy-enabled:false}") private boolean returnPolicyEnabled;
    @org.springframework.beans.factory.annotation.Value("${app.rental-balance-enabled:false}") private boolean rentalBalanceEnabled;
    @org.springframework.beans.factory.annotation.Autowired private RentalBalanceService rentalBalances;
    private final ReturnPolicy returnPolicies;
    @org.springframework.beans.factory.annotation.Autowired private QrReconciliationReader qrReads;
    @org.springframework.beans.factory.annotation.Autowired private ReturnSettlementService settlements;
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;
    private final LicenseService licenses;
    private final AccountService accounts;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired private VerifiedEmailGuard emailVerification;
    @org.springframework.beans.factory.annotation.Autowired private com.carrental.security.CompensationGuard compensation;

    public BookingService(BookingRepository r, VehicleService v, BranchService b, LicenseService l, AccountService a, JdbcTemplate j, Clock c, ReturnPolicy returnPolicies) {
        repo = r; vehicles = v; branches = b; licenses = l; accounts = a; jdbc = j; clock = c; this.returnPolicies = returnPolicies;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean blocksVehicleSpecCorrection(String vehicleId) {
        Instant now = clock.instant();
        return repo.lockScheduleByVehicleId(vehicleId).stream().anyMatch(booking -> UnfinishedBookings.unfinished(booking, now));
    }

    /** NV6: any booking still holding the car's schedule (on trip, confirmed, live hold, or a day kept after an early return). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean blocksVehicleTransfer(String vehicleId) {
        Instant now = clock.instant();
        return repo.lockScheduleByVehicleId(vehicleId).stream().anyMatch(booking -> SchedulePolicy.occupies(slot(booking), now));
    }

    public record MaintenanceImpact(String bookingId, String status, Instant startAt, Instant endAt,
                                    String pickupBranchId, String returnBranchId, Instant holdExpiresAt) {}
    /**
     * NV5: bookings a car in maintenance cannot serve — live PENDING holds and CONFIRMED trips not handed over yet
     * (also when the pickup time has passed). Latest first, the order Staff cancels a chain in. Locks the schedule.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<MaintenanceImpact> maintenanceImpact(String vehicleId) {
        Instant now = clock.instant();
        return repo.lockScheduleByVehicleId(vehicleId).stream()
            .filter(b -> "CONFIRMED".equals(b.status) || ("PENDING".equals(b.status) && b.expiresAt != null && b.expiresAt.isAfter(now)))
            .sorted(Comparator.comparing((Booking b) -> b.startAt).reversed().thenComparing(b -> b.id))
            .map(b -> new MaintenanceImpact(b.id, b.status, b.startAt, b.endAt, b.pickupBranchId, b.returnBranchId,
                "PENDING".equals(b.status) ? b.expiresAt : null)).toList();
    }

    public record DocumentsGap(String bookingId, String status, Instant startAt, Instant endAt) {}
    /** NV7: confirmed or live-held bookings of the car whose return day falls after the given papers expire (caller locked the car). */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<DocumentsGap> bookingsBeyondDocuments(String vehicleId, LocalDate inspection, LocalDate insurance) {
        Instant now = clock.instant();
        return repo.lockScheduleByVehicleId(vehicleId).stream()
            .filter(b -> "CONFIRMED".equals(b.status) || ("PENDING".equals(b.status) && b.expiresAt.isAfter(now)))
            .filter(b -> vehicles.documentIssue(inspection, insurance, b.endAt) != null)
            .sorted(Comparator.comparing((Booking b) -> b.startAt))
            .map(b -> new DocumentsGap(b.id, b.status, b.startAt, b.endAt)).toList();
    }

    /** NV3: the vehicle is out with a customer (handed over, not yet received back). Caller holds the vehicle lock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean vehicleOnTrip(String vehicleId) {
        return repo.lockScheduleByVehicleId(vehicleId).stream().anyMatch(booking -> "IN_PROGRESS".equals(booking.status));
    }

    /** NV3: store the booking's condition photo set; the caller locked the booking with lockDepositBooking. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void storeConditionSet(Booking b, String json) { b.conditionSet = json; repo.flush(); }

    public record Input(String vehicleId, String pickupBranchId, String returnBranchId, Instant startAt, Instant endAt, Long expectedTotal, LocalDate pickupDate, LocalDate returnDate, String returnPolicyVersion, Boolean returnPolicyAccepted) {
        public Input(String vehicleId, String pickupBranchId, String returnBranchId, Instant startAt, Instant endAt, Long expectedTotal, LocalDate pickupDate, LocalDate returnDate) {
            this(vehicleId, pickupBranchId, returnBranchId, startAt, endAt, expectedTotal, pickupDate, returnDate, null, null);
        }
        public Input(String vehicleId, String pickupBranchId, String returnBranchId, Instant startAt, Instant endAt, Long expectedTotal) {
            this(vehicleId, pickupBranchId, returnBranchId, startAt, endAt, expectedTotal, null, null);
        }
    }

    public record View(String id, String userId, String vehicleId, String customerName, String vehicleName,
                       String pickupBranchId, String returnBranchId, String pickupName, String returnName,
                       String actualReturnBranchId, Instant startAt, Instant endAt, Instant expiresAt,
                       String status, long dailyPrice, int rentalDays, long rentalTotal, long oneWayFee,
                       long total, long version, Instant createdAt, String policyVersion, Deposit deposit, ReturnPolicy.View returnPolicy,
                       ReturnPolicy.Assessment returnAssessment, ReturnSettlementService.Summary returnSettlement,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       ScheduleWarnings scheduleWarnings,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       QrReconciliationPolicy.Summary qrReconciliation,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       RentalBalanceService.Summary rentalBalance,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                       java.util.Map<String, Object> vehicleSwap) {}

    public record ScheduleWarnings(Instant checkedAt, List<ScheduleRiskPolicy.Risk> items) {}

    public record Deposit(boolean required, long amount, String policy, String method, String mode,
                          Instant approvedAt, Instant paymentDueAt, Instant reviewDueAt, Instant originalHoldUntil,
                          Instant reportedAt, String receiverSnapshot, String txnRef, String cancellationKind,
                          long appliedAmount, long receivedAmount, long missingAmount, long excessAmount) {}

    public View view(Booking b) {
        return view(b, null);
    }

    private View view(Booking b, ScheduleWarnings warnings) {
        return view(b, warnings, null, clock.instant());
    }

    private View view(Booking b, ScheduleWarnings warnings, QrReconciliationPolicy.Summary qr, Instant now) {
        return view(b, warnings, qr, now, false);
    }

    /** staffView adds who recorded the remaining rent and the reversal log (Staff/Admin only). */
    private View view(Booking b, ScheduleWarnings warnings, QrReconciliationPolicy.Summary qr, Instant now, boolean staffView) {
        long received = jdbc.queryForObject(
            "select coalesce(sum(amount),0) from payment_transactions where booking_id=? and status='SUCCEEDED'",
            Long.class, b.id
        );
        long applied = jdbc.queryForObject(
            "select coalesce(sum(applied_amount),0) from payment_transactions where booking_id=? and status='SUCCEEDED'",
            Long.class, b.id
        );
        long missing = Math.max(0, b.depositAmount - received);
        long excess = Math.max(0, received - b.depositAmount);
        String mode = received > b.depositAmount ? "EXCESS" : received >= b.depositAmount ? "FULL" : "PARTIAL";
        return new View(
            b.id, b.userId, b.vehicleId, b.customerName, b.vehicleName,
            b.pickupBranchId, b.returnBranchId, b.pickupName, b.returnName,
            b.actualReturnBranchId, b.startAt, b.endAt, b.expiresAt,
            ("PENDING".equals(b.status) && !b.expiresAt.isAfter(now) ? "EXPIRED" : b.status), b.dailyPrice, b.rentalDays, b.rentalTotal, b.oneWayFee,
            b.total, b.version, b.createdAt, b.policyVersion,
            new Deposit(
                b.depositRequired, b.depositAmount, b.depositPolicy, b.depositMethod, mode,
                b.depositApprovedAt, b.paymentDueAt, b.reviewDueAt, b.originalHoldUntil,
                b.reportedAt, b.depositReceiverSnapshot, b.depositTxnRef, b.cancellationKind,
                applied, received, missing, excess
            ), returnPolicies.view(b.returnPolicyVersion, b.returnPolicySnapshot, b.returnPolicyAcceptedAt), returnPolicies.assessment(b.returnAssessment), settlements.summary(b.id, returnPolicies.assessment(b.returnAssessment)), warnings, qr,
            rentalBalances.summary(b, staffView),
            VehicleSwapPolicy.view(b.vehicleSwapProposal, now)
        );
    }

    public String effective(Booking b) {
        return "PENDING".equals(b.status) && !b.expiresAt.isAfter(clock.instant()) ? "EXPIRED" : b.status;
    }

    public record Report(long total, Map<String, Long> byStatus, long completed) {}

    public Report report(Instant from, Instant to, Instant asOf) {
        var counts = new LinkedHashMap<String, Long>();
        for (String status : List.of("PENDING", "CONFIRMED", "IN_PROGRESS", "RETURNED", "COMPLETED", "CANCELLED", "REJECTED", "EXPIRED")) {
            counts.put(status, 0L);
        }
        jdbc.query("select case when status='PENDING' and expires_at<=? then 'EXPIRED' else status end as report_status,count(*) as amount from bookings where created_at>=? and created_at<? group by report_status",
            (java.sql.ResultSet rs) -> { counts.put(rs.getString("report_status"), rs.getLong("amount")); },
            java.sql.Timestamp.from(asOf), java.sql.Timestamp.from(from), java.sql.Timestamp.from(to));
        long completed = jdbc.queryForObject(
            "select count(*) from (select booking_id,min(occurred_at) as completed_at from booking_status_history where next_status='COMPLETED' group by booking_id) first_completion where completed_at>=? and completed_at<?",
            Long.class, java.sql.Timestamp.from(from), java.sql.Timestamp.from(to));
        return new Report(counts.values().stream().mapToLong(Long::longValue).sum(), Collections.unmodifiableMap(counts), completed);
    }

    public boolean canRead(Actor a, Booking b) {
        return a.is("ADMIN") || (a.is("USER") && b.userId.equals(a.id())) ||
               (a.is("STAFF") && (branches.assigned(a, b.pickupBranchId) || branches.assigned(a, b.returnBranchId)));
    }

    /** D3: time the booking was closed by cancellation/rejection (latest transition), or null if never closed. */
    public Instant closedAt(String id) {
        return jdbc.query("select max(occurred_at) from booking_status_history where booking_id=? and next_status in ('CANCELLED','REJECTED')",
            rs -> { if (!rs.next()) return null; var t = rs.getTimestamp(1); return t == null ? null : t.toInstant(); }, id);
    }

    /** Pickup/return branches and the Vietnam pickup date of a booking the actor may read (trip route suggestions). */
    public record TripEnds(String bookingId, String pickupBranchId, String returnBranchId, LocalDate pickupDate) {}
    @Transactional(readOnly = true)
    public TripEnds tripEnds(Actor a, String id) {
        Booking b = require(a, id);
        return new TripEnds(b.id, b.pickupBranchId, b.returnBranchId, b.startAt.atZone(RentalTerms.VIETNAM).toLocalDate());
    }

    public Booking require(Actor a, String id) {
        Booking b = repo.findById(id).orElseThrow(DomainException::missing);
        if (!canRead(a, b)) throw DomainException.missing();
        return b;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<View> list(Actor a) {
        var visible = (a.is("USER") ? repo.findByUserIdOrderByCreatedAtDescIdAsc(a.id()) : repo.findAllByOrderByCreatedAtDescIdAsc())
            .stream().filter(b -> canRead(a, b)).toList();
        var now = clock.instant();
        var warnings = scheduleWarnings(a, visible, now);
        var qr = qrSummaries(visible, now);
        boolean staffView = a.is("STAFF") || a.is("ADMIN");
        return visible.stream().map(b -> view(b, warnings.get(b.id), qr.get(b.id), now, staffView)).toList();
    }

    private Map<String, ScheduleWarnings> scheduleWarnings(Actor actor, List<Booking> visible, Instant now) {
        if ((!actor.is("STAFF") && !actor.is("ADMIN")) || visible.isEmpty()) return Map.of();
        var schedule = repo.searchSchedule(visible.stream().map(b -> b.vehicleId).distinct().toList(), now);
        var readableIds = schedule.stream().filter(b -> canRead(actor, b)).map(b -> b.id).collect(Collectors.toSet());
        var byVehicle = schedule.stream().collect(Collectors.groupingBy(b -> b.vehicleId));
        Map<String, List<ScheduleRiskPolicy.Risk>> byBooking = new HashMap<>();
        for (var rows : byVehicle.values()) {
            for (var risk : ScheduleRiskPolicy.classify(rows.stream().map(this::slot).toList(), now)) {
                if (!readableIds.contains(risk.bookingId())
                        || (risk.relatedBookingId() != null && !readableIds.contains(risk.relatedBookingId()))) continue;
                byBooking.computeIfAbsent(risk.bookingId(), key -> new ArrayList<>()).add(risk);
            }
        }
        Map<String, ScheduleWarnings> result = new HashMap<>();
        for (var b : visible) result.put(b.id, new ScheduleWarnings(now, List.copyOf(byBooking.getOrDefault(b.id, List.of()))));
        return result;
    }

    private Map<String, QrReconciliationPolicy.Summary> qrSummaries(List<Booking> visible, Instant now) {
        var qr = visible.stream().filter(b -> b.depositRequired && DepositPolicy.isDemoQrMethod(b.depositMethod)).toList();
        var facts = qrReads.read(qr.stream().map(b -> b.id).toList());
        Map<String, QrReconciliationPolicy.Summary> result = new HashMap<>();
        for (var b : qr) {
            var f = facts.get(b.id);
            var receipts = f.receipts().stream().map(p -> new QrReconciliationPolicy.Receipt(p.status(), p.amount(), p.appliedAmount(),
                    p.transferTime(), p.verifiedAt(), f.refundedPaymentIds().contains(p.id()))).toList();
            result.put(b.id, QrReconciliationPolicy.classify(new QrReconciliationPolicy.Booking(b.depositRequired, b.depositMethod,
                    b.status, b.depositAmount, b.expiresAt, b.depositApprovedAt, b.paymentDueAt, b.reviewDueAt, b.reportedAt), receipts, f.hasRetryEvent(), now));
        }
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public View reconciliationView(Actor actor, String id) {
        var b = require(actor, id);
        var now = clock.instant();
        return view(b, null, qrSummaries(List.of(b), now).get(b.id), now);
    }

    public List<String> bookingIdsForVehicle(String vehicleId) {
        return repo.findByVehicleIdOrderByStartAtAsc(vehicleId).stream().map(b -> b.id).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object detail(Actor a, String id) {
        Booking b = require(a, id);
        var result = new LinkedHashMap<String, Object>();
        var now = clock.instant();
        result.put("booking", view(b, scheduleWarnings(a, List.of(b), now).get(b.id), qrSummaries(List.of(b), now).get(b.id), now, a.is("STAFF") || a.is("ADMIN")));
        result.put("history", jdbc.queryForList("select previous_status,next_status,occurred_at,reason from booking_status_history where booking_id=? order by occurred_at", id));
        result.put("records", jdbc.queryForList("select kind,occurred_at,condition_note,maintenance,fuel_level,odometer_km from vehicle_handover_records where booking_id=? order by occurred_at", id));
        if (a.is("STAFF")) result.put("license", licenses.forBooking(b.userId));
        return result;
    }

    public byte[] licensePhoto(Actor a, String id, String side) {
        return licenses.photo(photoBooking(a, id).userId, side);
    }

    private Booking photoBooking(Actor a, String id) {
        Booking b = require(a, id);
        branches.requireStaff(a, b.pickupBranchId);
        if (!Set.of("PENDING", "CONFIRMED").contains(effective(b)))
            throw DomainException.conflict("Chỉ xem/kiểm tra ảnh cho đơn đang chờ xác nhận hoặc chờ giao xe.");
        return b;
    }

    @Transactional
    public LicenseService.View reviewLicensePhotos(Actor a, String id, long version, boolean approve, String reason) {
        vehicles.lock(repo.findVehicleIdById(id).orElseThrow(DomainException::missing));
        repo.lock(id).orElseThrow(DomainException::missing);
        var b = photoBooking(a, id);
        return licenses.review(b.userId, a, version, approve, reason);
    }

    public SchedulePolicy.Slot slot(Booking b) {
        boolean calendar = RentalTerms.CALENDAR_POLICY.equals(b.policyVersion);
        boolean received = calendar && Set.of("RETURNED", "COMPLETED").contains(b.status);
        return new SchedulePolicy.Slot(b.id, received ? b.returnBranchId : b.pickupBranchId, b.returnBranchId, b.startAt, b.endAt, b.status, b.expiresAt, calendar, b.userId);
    }

    public void schedule(Vehicle v, Booking added, String excluded) {
        var existing = repo.lockScheduleByVehicleId(v.id);
        var rows = new ArrayList<>(existing.stream().filter(b -> !b.id.equals(excluded)).map(this::slot).toList());
        var addedSlot = added == null ? null : slot(added);
        if (addedSlot != null) rows.add(addedSlot);
        SchedulePolicy.validate(v.currentBranchId, rows, clock.instant(), addedSlot);
    }

    private Booking prepare(Actor a, Input i, Vehicle v, boolean quote) {
        a.require("USER");
        Instant now = clock.instant();
        ensureNotPausedForLapses(a.id(), now);
        boolean calendar = i.pickupDate() != null || i.returnDate() != null;
        if (calendar && (i.startAt() != null || i.endAt() != null))
            throw DomainException.bad("Không trộn ngày thuê với thời gian thuê cũ.");
        var period = calendar ? RentalTerms.calendar(i.pickupDate(), i.returnDate(), now) : null;
        Instant start = calendar ? period.start() : i.startAt();
        Instant end = calendar ? period.end() : i.endAt();
        int rentalDays = calendar ? period.days() : RentalTerms.days(start, end, now);
        if (!"ACTIVE".equals(v.status)) throw DomainException.conflict("Xe không hoạt động.");
        vehicles.requireDocuments(v, end);
        licenses.eligible(a.id(), v.transmission, v.seats, end);
        Booking b = new Booking();
        b.userId = a.id();
        b.vehicleId = v.id;
        b.pickupBranchId = i.pickupBranchId();
        b.returnBranchId = i.returnBranchId();
        var route = branches.bookingRoute(i.pickupBranchId(), i.returnBranchId());
        b.pickupName = route.pickupName();
        b.returnName = route.returnName();
        b.oneWayFee = route.fee();
        b.startAt = start;
        b.endAt = end;
        b.createdAt = now;
        b.expiresAt = calendar ? period.holdUntil() : RentalTerms.holdUntil(b.startAt, now);
        b.rentalDays = rentalDays;
        b.dailyPrice = v.dailyPrice;
        b.rentalTotal = RentalTerms.rent(b.dailyPrice, b.rentalDays);
        b.total = RentalTerms.total(b.rentalTotal, b.oneWayFee);
        b.customerName = accounts.profile(a.id()).fullName();
        b.vehicleName = v.name;
        b.status = "PENDING";
        b.policyVersion = calendar ? RentalTerms.CALENDAR_POLICY : "rental-2026-09-28";
        if (returnPolicyEnabled && calendar) {
            b.returnPolicyVersion = ReturnPolicy.VERSION;
            b.returnPolicySnapshot = returnPolicies.snapshot(b.dailyPrice);
        }
        if (rentalBalanceEnabled) b.rentalBalancePolicy = RentalBalanceService.VERSION;
        if (depositEnabled) {
            b.depositRequired = true;
            b.depositAmount = DepositPolicy.amount(b.rentalTotal);
            b.depositPolicy = "VNPAY_SANDBOX".equals(depositMethod) ? DepositPolicy.VNPAY_VERSION : DepositPolicy.QR_VERSION;
            b.depositMethod = "VNPAY_SANDBOX".equals(depositMethod) ? "VNPAY_SANDBOX" : "DEMO_QR_MANUAL";
            if (DepositPolicy.isVnpayMethod(b.depositMethod) && b.depositAmount < DepositPolicy.DEPOSIT_MIN_AMOUNT)
                throw DomainException.bad("Tiền cọc dưới mức tối thiểu " + DepositPolicy.DEPOSIT_MIN_AMOUNT + " đ; chưa thể đặt xe này.");
        }
        if (quote) {
            var rows = new ArrayList<>(repo.findByVehicleIdOrderByStartAtAsc(v.id).stream().map(this::slot).toList());
            var addedSlot = slot(b);
            rows.add(addedSlot);
            SchedulePolicy.validate(v.currentBranchId, rows, now, addedSlot);
        } else {
            schedule(v, b, null);
        }
        ensureNoActiveUserOverlap(a.id(), b.startAt, b.endAt, null, now, true);
        return b;
    }

    @Transactional // not read-only: license eligibility takes a write lock, which MySQL refuses in a read-only transaction
    public View quote(Actor a, Input i) {
        return view(prepare(a, i, vehicles.get(i.vehicleId()), true));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View create(Actor a, Input i) {
        a.require("USER");
        // Lock Account -> Vehicle -> Booking consistently across create and CONFIRMED to avoid deadlock and open snapshot after user lock.
        accounts.lock(a.id());
        compensation.requireNoOverdueDebt(a);
        if (emailVerification != null) emailVerification.requireVerifiedUser(a);
        Booking b = prepare(a, i, vehicles.lock(i.vehicleId()), false);
        licenses.requirePhotos(a.id(), false);
        if (i.expectedTotal() == null || i.expectedTotal() != b.total)
            throw DomainException.conflict("Giá đã thay đổi hoặc chưa xác nhận báo giá. Vui lòng kiểm tra lại.");
        if (!Objects.equals(i.returnPolicyVersion(), b.returnPolicyVersion))
            throw DomainException.conflict("Chính sách trả xe đã thay đổi. Vui lòng kiểm tra lại báo giá.");
        if (b.returnPolicyVersion != null) {
            if (!Boolean.TRUE.equals(i.returnPolicyAccepted()))
                throw DomainException.bad("Cần xác nhận đã đọc chính sách trả xe sớm/muộn.");
            b.returnPolicyAcceptedAt = clock.instant();
        } else if (Boolean.TRUE.equals(i.returnPolicyAccepted())) {
            throw DomainException.conflict("Chính sách trả xe không áp dụng. Vui lòng kiểm tra lại báo giá.");
        }
        repo.saveAndFlush(b);
        history(b, null, a, "Tạo yêu cầu thuê");
        return view(b);
    }

    /**
     * fuelLevel (0–8 on an 8-step gauge) and odometerKm are the L5 handover/return readings; null where not applicable.
     * customerContacted (L6/Q6): Staff/Admin confirm they told the customer before a BUSINESS cancellation.
     */
    public record Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance, String cancellationKind,
                         LocalDate returnPreviewDate, Long expectedLateAmount, Integer fuelLevel, Long odometerKm, boolean customerContacted,
                         Instant customerReportedAt, String reportChannel) {
        /** Q-NS (4.2): when and through which channel the customer asked to cancel; Staff records it for a late entry. */
        public Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance, String cancellationKind,
                      LocalDate returnPreviewDate, Long expectedLateAmount, Integer fuelLevel, Long odometerKm, boolean customerContacted) {
            this(next, version, reason, condition, licenseChecked, maintenance, cancellationKind, returnPreviewDate, expectedLateAmount, fuelLevel, odometerKm, customerContacted, null, null);
        }
        public Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance, String cancellationKind,
                      LocalDate returnPreviewDate, Long expectedLateAmount, Integer fuelLevel, Long odometerKm) {
            this(next, version, reason, condition, licenseChecked, maintenance, cancellationKind, returnPreviewDate, expectedLateAmount, fuelLevel, odometerKm, false);
        }
        public Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance, String cancellationKind,
                      LocalDate returnPreviewDate, Long expectedLateAmount) {
            this(next, version, reason, condition, licenseChecked, maintenance, cancellationKind, returnPreviewDate, expectedLateAmount, null, null);
        }
        public Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance, String cancellationKind) {
            this(next, version, reason, condition, licenseChecked, maintenance, cancellationKind, null, null);
        }
        public Action(String next, long version, String reason, String condition, boolean licenseChecked, boolean maintenance) {
            this(next, version, reason, condition, licenseChecked, maintenance, null);
        }
    }

    public record ReturnPreview(long version, ReturnPolicy.Assessment assessment) {}
    @Transactional(readOnly = true)
    public ReturnPreview returnPreview(Actor a, String id) {
        var b = require(a, id);
        branches.requireStaff(a, b.returnBranchId);
        if (!"IN_PROGRESS".equals(b.status)) throw DomainException.conflict("Chỉ xem trước nhận trả đơn đang thuê.");
        return new ReturnPreview(b.version, assessReturn(b));
    }
    private ReturnPolicy.Assessment assessReturn(Booking b) {
        if (b.returnPolicyVersion == null || !RentalTerms.CALENDAR_POLICY.equals(b.policyVersion)
            || (!ReturnPolicy.VERSION.equals(b.returnPolicyVersion) && !b.pickupBranchId.equals(b.returnBranchId)))
            throw DomainException.conflict("Đơn không áp dụng chính sách nhận trả mới.");
        return returnPolicies.assess(returnPolicies.view(b.returnPolicyVersion, b.returnPolicySnapshot, b.returnPolicyAcceptedAt), b.endAt, clock.instant());
    }

    @Transactional
    public Booking change(Actor a, String id, Action action) {
        // Cancellation can enter the deposit workflow too: keep the same order for every transition.
        accounts.lock(repo.findUserIdById(id).orElseThrow(DomainException::missing));
        String vehicleId = repo.findVehicleIdById(id).orElseThrow(DomainException::missing);
        Vehicle vehicle = vehicles.lock(vehicleId);
        Booking b = repo.lock(id).orElseThrow(DomainException::missing);
        if (!canRead(a, b)) throw DomainException.forbidden();
        if (b.version != action.version()) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi xử lý.");
        String old = effective(b), next = action.next();
        if (next == null) throw DomainException.bad("Thiếu trạng thái.");
        String historyReason = action.reason() != null ? action.reason() : action.condition();
        switch (next) {
            case "CANCELLED" -> {
                if (!Set.of("PENDING", "CONFIRMED").contains(old)) throw DomainException.conflict("Không thể hủy ở trạng thái này.");
                // L6/Q6: only the pickup branch hands the car over, so only its Staff cancel (the return branch can read the booking).
                if (a.is("STAFF")) branches.requireStaff(a, b.pickupBranchId);
                if (a.is("USER") && Duration.between(clock.instant(), b.startAt).compareTo(Duration.ofHours(24)) < 0)
                    throw DomainException.bad("Cần liên hệ Staff khi còn dưới 24 giờ.");
                reason(action.reason());
                // L6/Q6: a deposit booking always needs the cause; a booking without deposit may record it (Staff/Admin only).
                if (b.depositRequired || (!a.is("USER") && action.cancellationKind() != null)) {
                    b.cancellationKind = a.is("USER") ? "EARLY_USER" : action.cancellationKind();
                    if (!Set.of("EARLY_USER", "BUSINESS", "LATE_CUSTOMER").contains(b.cancellationKind == null ? "" : b.cancellationKind))
                        throw DomainException.bad("Chọn doanh nghiệp hủy hoặc khách hủy sát giờ để xử lý cọc.");
                    if (!a.is("USER") && "EARLY_USER".equals(b.cancellationKind))
                        throw DomainException.bad("Chọn đúng nguyên nhân khách hủy; hệ thống tự kiểm tra mốc 24 giờ.");
                    if ("BUSINESS".equals(b.cancellationKind) && !action.customerContacted())
                        throw DomainException.bad("Doanh nghiệp hủy: cần xác nhận đã liên hệ báo khách trước khi hủy.");
                    Instant reportedAt = null;
                    if ("LATE_CUSTOMER".equals(b.cancellationKind) && a.is("STAFF")) {
                        reportedAt = customerReport(b, action);
                        if (reportedAt != null) historyReason = action.reason() + " | Khách báo hủy lúc "
                            + REPORT_TIME.format(reportedAt.atZone(RentalTerms.VIETNAM)) + " (giờ Việt Nam) qua " + REPORT_CHANNELS.get(action.reportChannel());
                    }
                    // Q-NS (4): the 24-hour mark counts from when the customer asked, when Staff recorded it.
                    if ("LATE_CUSTOMER".equals(b.cancellationKind) && DepositPolicy.early(reportedAt != null ? reportedAt : clock.instant(), b.startAt))
                        b.cancellationKind = "EARLY_USER";
                }
                // L9 (Q8): rent already recorded at the branch is owed back in full, whoever cancels.
                rentalBalances.markRefundDue(a, b, "Đơn bị hủy: " + action.reason());
                schedule(vehicle, null, b.id);
            }
            case "CONFIRMED", "REJECTED" -> {
                branches.requireStaff(a, b.pickupBranchId);
                if (!"PENDING".equals(old)) throw DomainException.conflict("Đơn không còn chờ xác nhận.");
                if ("CONFIRMED".equals(next) && b.depositRequired)
                    throw DomainException.bad("Đơn có cọc phải duyệt hồ sơ và đóng cọc; không xác nhận thủ công.");
                if ("REJECTED".equals(next)) {
                    b.cancellationKind = "BUSINESS";
                    reason(action.reason());
                    schedule(vehicle, null, b.id);
                } else {
                    if (!"ACTIVE".equals(vehicle.status)) throw DomainException.conflict("Xe không hoạt động.");
                    vehicles.requireDocuments(vehicle, b.endAt);
                    licenses.eligible(b.userId, vehicle.transmission, vehicle.seats, b.endAt);
                    licenses.requirePhotos(b.userId, true);
                    schedule(vehicle, null, null);
                    ensureNoActiveUserOverlap(b.userId, b.startAt, b.endAt, b.id, clock.instant(), false);
                }
            }
            case "IN_PROGRESS" -> {
                branches.requireStaff(a, b.pickupBranchId);
                if (!"CONFIRMED".equals(old) || clock.instant().isBefore(b.startAt) || !clock.instant().isBefore(b.endAt))
                    throw DomainException.conflict("Chỉ giao đơn đã xác nhận trong khoảng thuê; chưa hỗ trợ giao sớm/no-show.");
                if (RentalTerms.CALENDAR_POLICY.equals(b.policyVersion) &&
                    !clock.instant().atZone(RentalTerms.VIETNAM).toLocalDate().equals(b.startAt.atZone(RentalTerms.VIETNAM).toLocalDate()))
                    throw DomainException.conflict("Chỉ xác nhận giao xe trong ngày nhận đã đặt.");
                if (!"ACTIVE".equals(vehicle.status) || !vehicle.currentBranchId.equals(b.pickupBranchId))
                    throw DomainException.conflict("Xe không sẵn sàng tại chi nhánh nhận.");
                vehicles.requireDocuments(vehicle, b.endAt);
                if (repo.lockScheduleByVehicleId(vehicle.id).stream().anyMatch(x -> !x.id.equals(b.id) && "IN_PROGRESS".equals(x.status)))
                    throw DomainException.conflict("Xe còn đang được thuê.");
                if (b.depositRequired) {
                    long applied = jdbc.queryForObject(
                        "select coalesce(sum(applied_amount),0) from payment_transactions where booking_id=? and status='SUCCEEDED'",
                        Long.class, b.id
                    );
                    if (applied < b.depositAmount) throw DomainException.bad("Đơn chưa có cọc đã đối soát đủ.");
                }
                if (rentalBalances.missing(b))
                    throw DomainException.bad("Cần ghi nhận phần tiền thuê còn lại (" + rentalBalances.due(b) + " đ) trước khi giao xe.");
                if (!action.licenseChecked()) throw DomainException.bad("Staff phải kiểm tra GPLX thực tế trước giao.");
                readings(action, true);
                reason(action.condition());
                licenses.verify(b.userId, a, vehicle.transmission, vehicle.seats, b.endAt);
            }
            case "RETURNED" -> {
                branches.requireStaff(a, b.returnBranchId);
                if (!"IN_PROGRESS".equals(old)) throw DomainException.conflict("Đơn chưa ở trạng thái đang thuê.");
                reason(action.condition());
                var handoverReading = handoverReading(b.id);
                if (handoverReading != null) {
                    readings(action, true);
                    if (action.odometerKm() < handoverReading)
                        throw DomainException.bad("Số km lúc trả (" + action.odometerKm() + ") nhỏ hơn lúc giao (" + handoverReading + "). Kiểm tra lại đồng hồ.");
                } else readings(action, false);
                if (b.returnPolicyVersion != null) {
                    var assessment = assessReturn(b);
                    if (!assessment.actualReturnDate().equals(action.returnPreviewDate()) || action.expectedLateAmount() == null
                        || assessment.amountVnd() != action.expectedLateAmount())
                        throw DomainException.conflict("Ngày hoặc khoản vượt hạn đã thay đổi. Vui lòng xem trước nhận trả lại.");
                    b.returnAssessment = returnPolicies.snapshot(assessment);
                }
                vehicle.currentBranchId = b.returnBranchId;
                b.actualReturnBranchId = b.returnBranchId;
                if (action.maintenance()) vehicle.status = "MAINTENANCE";
            }
            case "COMPLETED" -> {
                branches.requireStaff(a, b.returnBranchId);
                compensation.requireSettledBooking(b.id);
                if (!"RETURNED".equals(old)) throw DomainException.conflict("Cần nhận xe trước khi hoàn tất.");
                var assessment = returnPolicies.assessment(b.returnAssessment);
                if (assessment != null && assessment.pendingApproval())
                    throw DomainException.conflict("Còn khoản phạt khác chờ Admin duyệt. Chưa thể hoàn tất đơn.");
                if (assessment != null && settlements.summary(b.id, assessment).outstandingAmount() > 0)
                    throw DomainException.conflict("Khoản vượt hạn chưa thu. Chưa thể hoàn tất đơn; cần xử lý khoản còn phải thu.");
                if (rentalBalances.missing(b))
                    throw DomainException.conflict("Phần tiền thuê còn lại chưa được ghi nhận (bản ghi đã bị đảo). Ghi nhận lại trước khi hoàn tất.");
            }
            default -> throw DomainException.bad("Chuyển trạng thái không được hỗ trợ.");
        }
        b.status = next;
        repo.flush();
        history(b, old, a, historyReason);
        return b;
    }

    /** Q-NS channels Staff choose from, with the wording kept in the status history. */
    static final Map<String, String> REPORT_CHANNELS = Map.of("PHONE", "Điện thoại/hotline", "CHAT", "Tin nhắn/chat",
        "BRANCH", "Tại chi nhánh", "OTHER", "Khác");
    private static final java.time.format.DateTimeFormatter REPORT_TIME = java.time.format.DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private static final java.time.format.DateTimeFormatter VN_DATE = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** P5-LAPSE-LIMIT: a customer who let two approved deposit holds lapse within 24 hours waits before a new request. */
    private void ensureNotPausedForLapses(String userId, Instant now) {
        var until = DepositPolicy.requestsPausedUntil(repo.findLapsedDepositHolds(userId, now, now.minus(DepositPolicy.LAPSE_WINDOW)));
        if (until != null && until.isAfter(now))
            throw DomainException.conflict("Bạn đã để quá hạn đóng cọc " + DepositPolicy.LAPSE_LIMIT
                + " lần trong 24 giờ qua nên tạm thời chưa thể gửi yêu cầu thuê mới. Bạn có thể đặt lại sau "
                + REPORT_TIME.format(DepositPolicy.nextMinute(until).atZone(RentalTerms.VIETNAM)) + ".");
    }

    private void ensureNoActiveUserOverlap(String userId, Instant start, Instant end, String excludedId, Instant now, boolean customerFacing) {
        for (Booking other : repo.findActiveByUserId(userId, now)) {
            if (other.id.equals(excludedId)) continue;
            boolean overdue = SchedulePolicy.isOverdue(slot(other), now);
            boolean overlap = start.isBefore(other.endAt) && other.startAt.isBefore(end);
            if (!overdue && !overlap) continue;
            String fromDate = VN_DATE.format(other.startAt.atZone(RentalTerms.VIETNAM).toLocalDate());
            String toDate = VN_DATE.format(other.endAt.atZone(RentalTerms.VIETNAM).toLocalDate());
            String subject = customerFacing ? "Bạn" : "Tài khoản";
            if (overdue) {
                throw new ActiveBookingOverlapException(subject + " đang có đơn còn hiệu lực quá hạn chưa trả xe (mã "
                    + other.id + ", " + fromDate + " đến " + toDate
                    + "). Cần trả xe trước khi đặt hoặc xác nhận đơn mới; mỗi tài khoản chỉ thuê một xe trong cùng khoảng thời gian.");
            }
            throw new ActiveBookingOverlapException(subject + " đã có đơn còn hiệu lực trùng thời gian thuê (mã "
                + other.id + ", " + fromDate + " đến " + toDate
                + "). Mỗi tài khoản chỉ thuê một xe trong cùng khoảng thời gian.");
        }
    }

    /**
     * Q-NS (13/11/2026): Staff entering "khách yêu cầu hủy" after the pickup day (Vietnam) must record when and how the
     * customer asked; a request first made after the pickup day ended is a no-show, not a cancellation. Within the pickup
     * day the record is optional but checked when given. Admin is not checked (existing exception).
     */
    private Instant customerReport(Booking b, Action action) {
        LocalDate pickupDay = b.startAt.atZone(RentalTerms.VIETNAM).toLocalDate();
        Instant pickupDayEnd = pickupDay.plusDays(1).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        boolean late = !clock.instant().isBefore(pickupDayEnd);
        Instant at = action.customerReportedAt();
        String channel = action.reportChannel();
        if (at == null && channel == null) {
            if (late) throw DomainException.bad("Đã hết ngày nhận: ghi thời điểm và kênh khách báo hủy.");
            return null;
        }
        if (at == null || channel == null || !REPORT_CHANNELS.containsKey(channel))
            throw DomainException.bad("Ghi đủ thời điểm và kênh khách báo hủy (Điện thoại/hotline, Tin nhắn/chat, Tại chi nhánh, Khác).");
        if (at.isAfter(clock.instant())) throw DomainException.bad("Thời điểm khách báo hủy không được ở tương lai.");
        if (b.createdAt != null && at.isBefore(b.createdAt)) throw DomainException.bad("Thời điểm khách báo hủy không được trước lúc tạo đơn.");
        if (!at.isBefore(pickupDayEnd))
            throw DomainException.bad("Khách báo hủy sau khi hết ngày nhận: ghi nhận khách không đến nhận (no-show), không hủy theo yêu cầu của khách.");
        return at;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View settleReturn(Actor actor, String id, ReturnSettlementService.Input input) {
        var b=lockDepositBooking(id);
        if("RECEIPT".equals(input.kind())) branches.requireStaff(actor,b.returnBranchId);
        else if(Set.of("WAIVER","REVERSAL").contains(Objects.toString(input.kind(),""))) actor.require("ADMIN");
        else throw DomainException.bad("Thao tác khoản vượt hạn không hợp lệ.");
        var assessment=returnPolicies.assessment(b.returnAssessment);
        if(assessment==null || assessment.approvedAmount()<=0)
            throw DomainException.conflict("Đơn không có khoản vượt hạn cần xử lý.");
        var summary=settlements.summary(id,assessment);
        if(settlements.duplicate(actor,summary,input)) return view(b);
        if(!"RETURNED".equals(b.status)) throw DomainException.conflict("Chỉ xử lý trước khi hoàn tất đơn đã nhận trả.");
        if(b.version!=input.expectedVersion()) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi xử lý.");
        settlements.append(actor,id,summary,input);
        // Invalidate stale previews without rewriting original booking snapshots.
        jdbc.update("update bookings set version=version+1 where id=?",id);
        entityManager.refresh(b);
        return view(b);
    }

    public record PenaltyInput(java.math.BigDecimal amountVnd, String reason, long expectedVersion) {}
    public record PenaltyDecision(String status, String reason, long expectedVersion) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View proposePenalty(Actor actor, String id, PenaltyInput input) {
        var b = lockDepositBooking(id);
        branches.requireStaff(actor, b.returnBranchId);
        var assessment = penaltyAssessment(b, input.expectedVersion());
        reason(input.reason());
        long amount;
        try { amount = input.amountVnd().longValueExact(); }
        catch (ArithmeticException | NullPointerException e) { throw DomainException.bad("Số tiền phạt phải là VND nguyên dương."); }
        if (amount <= 0) throw DomainException.bad("Số tiền phạt phải là VND nguyên dương.");
        var penalties = new ArrayList<>(assessment.otherPenalties());
        penalties.add(new ReturnPolicy.OtherPenalty(UUID.randomUUID().toString(), amount, input.reason(), "PENDING_APPROVAL",
            actor.id(), clock.instant(), null, null, null));
        b.returnAssessment = returnPolicies.snapshot(assessment.withPenalties(penalties));
        repo.flush();
        return view(b);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View decidePenalty(Actor actor, String id, String penaltyId, PenaltyDecision input) {
        actor.require("ADMIN");
        var b = lockDepositBooking(id);
        var assessment = penaltyAssessment(b, input.expectedVersion());
        if (!Set.of("APPROVED", "REJECTED").contains(Objects.toString(input.status(), "")))
            throw DomainException.bad("Chọn duyệt hoặc từ chối khoản phạt.");
        if ("REJECTED".equals(input.status()) || input.reason() != null) reason(input.reason());
        var penalties = new ArrayList<>(assessment.otherPenalties());
        int index = -1;
        for (int i = 0; i < penalties.size(); i++) if (penalties.get(i).id().equals(penaltyId)) index = i;
        if (index < 0) throw DomainException.missing();
        var original = penalties.get(index);
        if (!"PENDING_APPROVAL".equals(original.status())) throw DomainException.conflict("Khoản phạt đã được quyết định.");
        penalties.set(index, new ReturnPolicy.OtherPenalty(original.id(), original.amountVnd(), original.reason(), input.status(),
            original.proposedBy(), original.proposedAt(), actor.id(), clock.instant(), input.reason()));
        var updated = assessment.withPenalties(penalties);
        try { updated.approvedAmount(); } catch (ArithmeticException e) { throw DomainException.bad("Tổng khoản phạt vượt giới hạn cho phép."); }
        b.returnAssessment = returnPolicies.snapshot(updated);
        repo.flush();
        return view(b);
    }

    private ReturnPolicy.Assessment penaltyAssessment(Booking b, long version) {
        if (!"RETURNED".equals(b.status)) throw DomainException.conflict("Chỉ xử lý khoản phạt của đơn đã nhận trả, chưa hoàn tất.");
        if (b.version != version) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi xử lý.");
        var assessment = returnPolicies.assessment(b.returnAssessment);
        if (assessment == null) {
            // Explicit Staff proposal also works for old bookings; no automatic late fee is backfilled.
            var returnedAt = jdbc.queryForObject("select occurred_at from vehicle_handover_records where booking_id=? and kind='RETURN'",
                java.sql.Timestamp.class, b.id).toInstant();
            assessment = new ReturnPolicy.Assessment(b.endAt.atZone(RentalTerms.VIETNAM).toLocalDate(),
                returnedAt.atZone(RentalTerms.VIETNAM).toLocalDate(), returnedAt, "UNASSESSED", 0, b.dailyPrice,
                0, "NOT_DUE", null, null, null, List.of());
        }
        return assessment;
    }

    static final long MAX_ODOMETER_KM = 10_000_000L;

    /** L5 (Q3): readings only, no fee. Required when the caller says so; otherwise both absent or both valid. */
    private static void readings(Action action, boolean required) {
        boolean none = action.fuelLevel() == null && action.odometerKm() == null;
        if (none && !required) return;
        if (action.fuelLevel() == null || action.odometerKm() == null)
            throw DomainException.bad("Cần ghi mức nhiên liệu (0–8 vạch) và số km trên đồng hồ.");
        if (action.fuelLevel() < 0 || action.fuelLevel() > 8) throw DomainException.bad("Mức nhiên liệu phải từ 0 đến 8 vạch.");
        if (action.odometerKm() < 0 || action.odometerKm() > MAX_ODOMETER_KM) throw DomainException.bad("Số km phải là số nguyên không âm hợp lệ.");
    }

    /** Odometer recorded at handover, or null when the handover predates L5 (no readings). */
    private Long handoverReading(String bookingId) {
        var rows = jdbc.queryForList("select odometer_km from vehicle_handover_records where booking_id=? and kind='HANDOVER'", Long.class, bookingId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private long appliedDeposit(String bookingId) {
        return jdbc.queryForObject(
            "select coalesce(sum(applied_amount),0) from payment_transactions where booking_id=? and status='SUCCEEDED'",
            Long.class, bookingId);
    }

    private static final Set<String> RENTAL_BALANCE_STATES = Set.of("CONFIRMED", "IN_PROGRESS", "RETURNED");

    /** L4: pickup-branch Staff records the remaining rent once (Q1, Q2). Returns the Staff view. */
    @Transactional
    public View recordRentalBalance(Actor actor, String id, RentalBalanceService.Input input) {
        var b = lockDepositBooking(id);
        branches.requireStaff(actor, b.pickupBranchId);
        if (b.rentalBalancePolicy == null) throw DomainException.conflict("Đơn không áp dụng ghi nhận phần tiền thuê còn lại.");
        if (rentalBalances.duplicateRecord(actor, b, input)) return view(b, null, null, clock.instant(), true);
        if (!RENTAL_BALANCE_STATES.contains(effective(b)))
            throw DomainException.conflict("Chỉ ghi nhận cho đơn đã xác nhận, đang thuê hoặc đã nhận trả, trước khi hoàn tất.");
        if (b.version != input.expectedVersion()) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi ghi nhận.");
        if (b.depositRequired && appliedDeposit(b.id) < b.depositAmount)
            throw DomainException.conflict("Cọc chưa được áp dụng đủ; chưa ghi nhận phần còn lại.");
        rentalBalances.record(actor, b, rentalBalances.due(b), input);
        repo.flush();
        return view(b, null, null, clock.instant(), true);
    }

    /** L4: Admin reverses the whole current record once, with a reason (Q1-b); pickup Staff then records again. */
    @Transactional
    public View reverseRentalBalance(Actor actor, String id, RentalBalanceService.ReverseInput input) {
        actor.require("ADMIN");
        var b = lockDepositBooking(id);
        if (b.rentalBalancePolicy == null) throw DomainException.conflict("Đơn không áp dụng ghi nhận phần tiền thuê còn lại.");
        if (rentalBalances.duplicateReverse(actor, b, input)) return view(b, null, null, clock.instant(), true);
        if (!RENTAL_BALANCE_STATES.contains(effective(b)))
            throw DomainException.conflict("Chỉ đảo bản ghi trước khi đơn hoàn tất.");
        if (b.version != input.expectedVersion()) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi đảo.");
        rentalBalances.reverse(actor, b, input);
        repo.flush();
        return view(b, null, null, clock.instant(), true);
    }

    /** L9 (Q8): Admin records the DEMO refund of the whole recorded rent of a cancelled booking. Returns the Staff view. */
    @Transactional
    public View refundRentalBalance(Actor actor, String id, RentalBalanceService.RefundInput input) {
        actor.require("ADMIN");
        var b = lockDepositBooking(id);
        if (b.rentalBalancePolicy == null) throw DomainException.conflict("Đơn không áp dụng ghi nhận phần tiền thuê còn lại.");
        if (rentalBalances.duplicateRefund(actor, b, input)) return view(b, null, null, clock.instant(), true);
        if (!"CANCELLED".equals(b.status)) throw DomainException.conflict("Chỉ ghi nhận hoàn tiền thuê cho đơn đã hủy.");
        if (b.version != input.expectedVersion()) throw DomainException.conflict("Đơn đã thay đổi. Tải lại trước khi ghi nhận hoàn.");
        rentalBalances.refund(actor, b, input);
        repo.flush();
        return view(b, null, null, clock.instant(), true);
    }

    public Booking lockDepositBooking(String id) {
        accounts.lock(repo.findUserIdById(id).orElseThrow(DomainException::missing));
        vehicles.lock(repo.findVehicleIdById(id).orElseThrow(DomainException::missing));
        var b = repo.lock(id).orElseThrow(DomainException::missing);
        entityManager.refresh(b, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return b;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public View requireDepositStaff(Actor staff,String id) {
        var b=lockDepositBooking(id);branches.requireStaff(staff,b.pickupBranchId);return view(b);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public View depositLock(String id) {
        return view(lockDepositBooking(id));
    }

    @Transactional
    public View approveDeposit(Actor staff, String id, long expectedVersion) {
        var b = lockDepositBooking(id);
        branches.requireStaff(staff, b.pickupBranchId);
        if (b.version != expectedVersion) throw DomainException.conflict("Đơn đã thay đổi. Vui lòng tải lại.");
        if (!b.depositRequired || !"PENDING".equals(effective(b))) throw DomainException.conflict("Đơn không còn chờ duyệt đóng cọc.");

        var v = vehicles.lock(b.vehicleId);
        if (!"ACTIVE".equals(v.status)) throw DomainException.conflict("Xe không còn sẵn sàng.");
        vehicles.requireDocuments(v, b.endAt);
        licenses.eligible(b.userId, v.transmission, v.seats, b.endAt);
        licenses.requirePhotos(b.userId, true);
        schedule(v, null, null);

        Instant now = clock.instant();
        if (b.depositApprovedAt == null) {
            b.depositApprovedAt = now;
            b.originalHoldUntil = b.expiresAt;
            b.paymentDueAt = DepositPolicy.paymentDueAt(now, b.originalHoldUntil);
            b.reviewDueAt = b.paymentDueAt;
            if (DepositPolicy.isDemoQrMethod(b.depositMethod)) {
                b.depositMode = "PARTIAL";
                b.depositReceiverSnapshot = buildReceiverSnapshot(b);
            }
            b.expiresAt = b.paymentDueAt;
        }
        b.depositApprovedBy = staff.id();
        b.depositLicenseVersion = licenses.forBooking(b.userId).version();
        repo.flush();
        return view(b);
    }

    private String buildReceiverSnapshot(Booking b) {
        return receiverSnapshot(requestCode(b.id), b.depositAmount, b.pickupName, b.customerName, receiverName, receiverBank, receiverAccount);
    }

    /**
     * RT-QRREAL: transfer details saved on the booking when the deposit is approved. The receiving account comes from
     * configuration; without one, the customer is pointed to the QR picture instead of a made-up account.
     */
    static String receiverSnapshot(String code, long amount, String branch, String customer, String name, String bank, String account) {
        var lines = new ArrayList<>(List.of("Mã yêu cầu: " + code, "Số tiền: " + amount + " VND", "Chi nhánh nhận: " + branch));
        String n = configured(name), k = configured(bank), a = configured(account);
        if (n == null && k == null && a == null) lines.add("Tài khoản nhận: theo mã QR ở trên");
        if (n != null) lines.add("Tên người nhận: " + n);
        if (k != null) lines.add("Ngân hàng: " + k);
        if (a != null) lines.add("Số tài khoản: " + a);
        lines.add("Nội dung chuyển khoản: " + code + " " + customer);
        return String.join("\n", lines);
    }

    private static String configured(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public View requirePayable(Actor user, String id) {
        user.require("USER");
        var b = lockDepositBooking(id);
        if (!b.userId.equals(user.id())) throw DomainException.missing();
        validateDeposit(b);
        return view(b);
    }

    private void validateDeposit(Booking b) {
        if (!b.depositRequired || b.depositApprovedAt == null || !"PENDING".equals(effective(b)))
            throw DomainException.conflict("Đơn chưa được duyệt đóng cọc hoặc đã hết hạn.");
        var v = vehicles.lock(b.vehicleId);
        if (!"ACTIVE".equals(v.status)) throw DomainException.conflict("Xe không còn sẵn sàng.");
        vehicles.requireDocuments(v, b.endAt);
        licenses.eligible(b.userId, v.transmission, v.seats, b.endAt);
        licenses.requirePhotos(b.userId, true);
        if (!Objects.equals(b.depositLicenseVersion, licenses.forBooking(b.userId).version()))
            throw DomainException.conflict("GPLX đã thay đổi sau duyệt. Cần nhân viên kiểm tra lại; hạn cọc không được kéo dài.");
        schedule(v, null, null);
        ensureNoActiveUserOverlap(b.userId, b.startAt, b.endAt, b.id, clock.instant(), false);
    }

    public record ReportInput(String transactionRef, Instant transferTime, String transferNote, String sourceAccount, String idempotencyKey) {}

    public static String requestCode(String id) { return "KD" + id.replace("-", "").toUpperCase(java.util.Locale.ROOT); }

    @Transactional
    public View reportDeposit(Actor user, String id, ReportInput input) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(user);
        user.require("USER");
        var b = lockDepositBooking(id);
        if (!b.userId.equals(user.id())) throw DomainException.missing();
        if (!DepositPolicy.isDemoQrMethod(b.depositMethod) || b.depositApprovedAt == null)
            throw DomainException.conflict("Đơn chưa được duyệt cọc QR.");
        if (b.reportedAt != null) return view(b); // Repeated reports cannot extend the original extension.
        if (!"PENDING".equals(effective(b)) || !clock.instant().isBefore(b.paymentDueAt))
            throw DomainException.conflict("Đã hết hạn báo chuyển khoản.");
        b.reportedAt = clock.instant();
        b.reviewDueAt = DepositPolicy.reviewDueAt(b.paymentDueAt, b.originalHoldUntil);
        b.expiresAt = b.reviewDueAt;
        jdbc.update("insert into payment_events(id,booking_id,kind,note,actor_id,created_at,event_key) values(?,?,?,?,?,?,?)",
            UUID.randomUUID().toString(), id, "TRANSFER_REPORTED", "Khách báo đã chuyển; chưa xác minh nhận tiền", user.id(),
            java.sql.Timestamp.from(clock.instant()), "report:" + id);
        repo.flush();
        return view(b);
    }

    public record VerifyInput(String transactionRef, long amountVnd, Instant transferTime, String transferNote,
                              String sourceAccount, String idempotencyKey, long expectedVersion, boolean verified) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public View confirmQrDeposit(String id, String ref) {
        var b = lockDepositBooking(id);
        if ("CONFIRMED".equals(b.status)) return view(b);
        validateDeposit(b);
        b.depositTxnRef = ref;
        b.status = "CONFIRMED";
        repo.flush();
        history(b, "PENDING", null, "Staff xác minh đủ cọc chuyển khoản QR");
        return view(b);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public View confirmPaidDeposit(String id, String ref) {
        var b = lockDepositBooking(id);
        if (ref.equals(b.depositTxnRef)) return view(b);
        if (b.depositTxnRef != null) throw DomainException.conflict("Đơn đã nhận cọc từ giao dịch khác.");
        validateDeposit(b);
        b.depositTxnRef = ref;
        b.status = "CONFIRMED";
        repo.flush();
        history(b, "PENDING", null, "VNPAY Sandbox xác minh cọc: " + ref);
        return view(b);
    }

    @Transactional
    public View noShow(Actor staff, String id, long expectedVersion, boolean contacted, boolean customerDidNotCancel, boolean notDelivered, String note) {
        var b = lockDepositBooking(id);
        branches.requireStaff(staff, b.pickupBranchId);
        reason(note);
        if (b.version != expectedVersion) throw DomainException.conflict("Đơn đã thay đổi.");
        // L9 (Q9): "đã liên hệ" is not "khách không báo hủy"; Staff confirms both.
        if (!contacted || !customerDidNotCancel || !notDelivered || !"CONFIRMED".equals(b.status) ||
            !clock.instant().atZone(RentalTerms.VIETNAM).toLocalDate().isAfter(b.startAt.atZone(RentalTerms.VIETNAM).toLocalDate()))
            throw DomainException.bad("Chỉ ghi nhận sau hết ngày nhận; cần xác nhận đã liên hệ, khách không báo hủy trước khi hết ngày nhận và chưa giao xe.");
        // L9 (Q8): a customer who paid the remaining rent at the branch came; this is not a no-show.
        if (b.rentalBalanceAmount != null)
            throw DomainException.conflict("Đơn đã ghi nhận phần tiền thuê còn lại (khách đã thanh toán tại chi nhánh); không ghi nhận khách không đến nhận. Nếu không giao được xe, hủy đơn theo nguyên nhân phù hợp.");
        if (jdbc.queryForObject("select count(*) from vehicle_handover_records where booking_id=? and kind='HANDOVER'", Long.class, id) > 0)
            throw DomainException.conflict("Đã có biên bản giao xe; không xử lý no-show.");
        // NV5c: when the shop could not supply a car (car in maintenance, swap not accepted) it is a business cancellation, never a no-show.
        var swap = VehicleSwapPolicy.read(b.vehicleSwapProposal);
        if ("MAINTENANCE".equals(vehicles.get(b.vehicleId).status) || (swap != null && !VehicleSwapPolicy.ACCEPTED.equals(swap.get("status"))))
            throw DomainException.conflict("Xe của đơn đang bảo trì hoặc việc đổi xe chưa được khách đồng ý; không ghi nhận khách không đến. Hủy đơn theo nguyên nhân kinh doanh.");
        schedule(vehicles.lock(b.vehicleId), null, b.id);
        b.cancellationKind = "NO_SHOW";
        b.status = "CANCELLED";
        repo.flush();
        history(b, "CONFIRMED", staff, "Khách không đến nhận, không báo hủy trước khi hết ngày nhận: " + note);
        return view(b);
    }

    private void reason(String text) {
        if (text == null || text.isBlank() || text.length() > 2000)
            throw DomainException.bad("Cần nội dung/lý do không rỗng, tối đa 2000 ký tự.");
    }

    public void history(Booking b, String old, Actor a, String reason) {
        jdbc.update("insert into booking_status_history(id,booking_id,previous_status,next_status,actor_id,occurred_at,reason) values(?,?,?,?,?,?,?)",
            UUID.randomUUID().toString(), b.id, old, b.status, a == null ? null : a.id(), java.sql.Timestamp.from(clock.instant()), reason);
    }

}
