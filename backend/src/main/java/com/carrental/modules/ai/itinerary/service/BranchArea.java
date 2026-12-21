package com.carrental.modules.ai.itinerary.service;

import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService.PublicView;
import java.util.Comparator;
import java.util.List;

/**
 * C-ITIN-AREA (14/12/2026, approved by the owner): the sightseeing area of a branch is every ACTIVE catalog place with
 * coordinates within {@link #KM} km in a straight line of the branch. One rule for the place list, the plan, its
 * suggestions and the chat. Straight-line distance says nothing about roads or opening hours.
 */
public final class BranchArea {
    public static final double KM = 30;

    private BranchArea() {}

    /** Straight-line kilometres from the branch, or NaN when the place has no coordinates. */
    public static double km(BranchService.Coordinates branch, PublicView place) {
        if (place.latitude() == null || place.longitude() == null) return Double.NaN;
        return ItineraryChatPlanner.meters(branch.latitude().doubleValue(), branch.longitude().doubleValue(),
            place.latitude().doubleValue(), place.longitude().doubleValue()) / 1000;
    }

    public static boolean contains(BranchService.Coordinates branch, PublicView place) {
        double km = km(branch, place);
        return !Double.isNaN(km) && km <= KM;
    }

    /** The places of the area in the catalog's own order. */
    public static List<PublicView> within(BranchService.Coordinates branch, List<PublicView> catalog) {
        return catalog.stream().filter(place -> contains(branch, place)).toList();
    }

    /** The places of the area, nearest first, ties by id. */
    public static List<PublicView> nearestFirst(BranchService.Coordinates branch, List<PublicView> catalog) {
        return within(branch, catalog).stream()
            .sorted(Comparator.<PublicView>comparingDouble(place -> km(branch, place)).thenComparing(PublicView::id))
            .toList();
    }
}
