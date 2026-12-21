package com.carrental.modules.operation.controller;

import com.carrental.modules.operation.service.ConditionPhotoService;
import com.carrental.security.Actor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/** NV3: condition photos. Reads need a signed-in user (user decision 21/12/2026); uploads are Staff only. */
@RestController
@RequestMapping("/api/v1")
public class ConditionPhotoController {
    private final ConditionPhotoService service;
    public ConditionPhotoController(ConditionPhotoService service) { this.service = service; }

    @PostMapping(value = "/vehicles/{id}/condition", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object photographVehicle(@AuthenticationPrincipal Actor a, @PathVariable String id, MultipartHttpServletRequest request) {
        return service.photographVehicle(a, id, request::getFile, request.getParameter("note"));
    }
    @GetMapping("/vehicles/{id}/condition")
    public Object vehicle(@PathVariable String id) { return service.vehicle(id); }
    @GetMapping("/vehicles/{id}/condition/{slot}")
    public ResponseEntity<byte[]> vehiclePhoto(@PathVariable String id, @PathVariable String slot) { return image(service.vehiclePhoto(id, slot)); }

    @PostMapping(value = "/bookings/{id}/condition-photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object photographBooking(@AuthenticationPrincipal Actor a, @PathVariable String id, MultipartHttpServletRequest request) {
        return service.photographBooking(a, id, request::getFile, request.getParameter("note"));
    }
    @PostMapping("/bookings/{id}/condition-response")
    public Object answer(@AuthenticationPrincipal Actor a, @PathVariable String id, @RequestBody ConditionPhotoService.Answer input) {
        return service.answer(a, id, input);
    }
    @GetMapping("/bookings/{id}/condition")
    public Object booking(@AuthenticationPrincipal Actor a, @PathVariable String id) { return service.booking(a, id); }
    @GetMapping("/bookings/{id}/condition/{source}/{slot}")
    public ResponseEntity<byte[]> bookingPhoto(@AuthenticationPrincipal Actor a, @PathVariable String id, @PathVariable String source, @PathVariable String slot) {
        return image(service.bookingPhoto(a, id, source, slot));
    }

    private static ResponseEntity<byte[]> image(byte[] bytes) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore().cachePrivate()).body(bytes);
    }
}
