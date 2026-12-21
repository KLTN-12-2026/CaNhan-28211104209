package com.carrental.modules.booking.entity;

import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;

@Entity
@Table(name = "bookings")
public class Booking {
    @Id public String id = UUID.randomUUID().toString();
    @Version public long version;
    public String userId;
    public String vehicleId;
    public String pickupBranchId;
    public String returnBranchId;
    public String actualReturnBranchId;
    public Instant startAt;
    public Instant endAt;
    public Instant createdAt;
    public Instant expiresAt;
    public String status;
    public long dailyPrice;
    public int rentalDays;
    public long rentalTotal;
    public long oneWayFee;
    public long total;
    public String customerName;
    public String vehicleName;
    public String pickupName;
    public String returnName;
    public String policyVersion;
    public String returnPolicyVersion;
    @Column(columnDefinition = "TEXT") public String returnPolicySnapshot;
    public Instant returnPolicyAcceptedAt;
    @Column(columnDefinition = "TEXT") public String returnAssessment;
    public boolean depositRequired;
    public long depositAmount;
    public String depositPolicy;
    public Instant depositApprovedAt;
    public String depositApprovedBy;
    public Long depositLicenseVersion;
    public String depositTxnRef;
    public String cancellationKind;
    public String depositMethod;
    public String depositMode;
    public Instant originalHoldUntil;
    public Instant paymentDueAt;
    public Instant reviewDueAt;
    public Instant reportedAt;
    public String depositReceiverSnapshot;
    /** L4 (V14): policy version when the remaining rent must be recorded before handover; null for older bookings. */
    public String rentalBalancePolicy;
    public Long rentalBalanceAmount;
    public String rentalBalanceMethod;
    public String rentalBalanceReference;
    public String rentalBalanceRecordedBy;
    public String rentalBalanceRecordedByName;
    public Instant rentalBalanceRecordedAt;
    public String rentalBalanceKey;
    public Boolean rentalBalanceDemo;
    @Column(columnDefinition = "TEXT") public String rentalBalanceLog;
    /** NV3: condition photo set taken for this booking's handover or return, with the customer's response (JSON). */
    @Column(columnDefinition = "TEXT") public String conditionSet;
    /** NV5c: latest proposal to move this booking to another car while its car is in maintenance (JSON). */
    @Column(columnDefinition = "TEXT") public String vehicleSwapProposal;
    /** NV5c: closed proposals (superseded, declined, accepted with the photo set they replaced), oldest first (JSON list). */
    @Column(columnDefinition = "TEXT") public String vehicleSwapHistory;
}
