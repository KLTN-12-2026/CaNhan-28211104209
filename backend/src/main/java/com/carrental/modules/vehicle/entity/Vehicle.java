package com.carrental.modules.vehicle.entity;

import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;

@Entity
@Table(name = "vehicles")
public class Vehicle {
    @Id public String id = UUID.randomUUID().toString();
    @Version public long version;
    public String name;
    public String plate;
    public String brandId;
    public String categoryId;
    public String homeBranchId;
    public String currentBranchId;
    public int seats;
    public String transmission;
    public long dailyPrice;
    public String status;
    public String description;
    @Column(columnDefinition = "TEXT") public String specHistory;
    /** NV3: current condition photo set (JSON); written by the operation module through VehicleService. */
    @Column(columnDefinition = "TEXT") public String conditionPhotos;
    /** NV6: branch transfers recorded by Admin (JSON array, oldest first). */
    @Column(columnDefinition = "TEXT") public String transferHistory;
    /** NV7: last day the registration inspection / compulsory insurance is valid (Vietnam calendar day). */
    public java.time.LocalDate inspectionExpiresOn;
    public java.time.LocalDate insuranceExpiresOn;
    @Column(updatable = false) public Instant createdAt;
}
