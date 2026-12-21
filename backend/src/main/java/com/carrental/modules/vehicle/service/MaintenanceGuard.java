package com.carrental.modules.vehicle.service;

/**
 * NV5 (user decision 21/12/2026): planned maintenance needs the exact list of affected bookings confirmed.
 * Implemented outside the vehicle module (it reads bookings); called with the car already locked.
 */
public interface MaintenanceGuard {
    /** Throws a 409 when the car's affected bookings are not the list the caller confirmed by {@code impactRevision}. */
    void beforePlannedMaintenance(String vehicleId, String impactRevision);
}
