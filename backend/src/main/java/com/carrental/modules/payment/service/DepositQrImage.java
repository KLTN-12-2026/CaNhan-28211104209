package com.carrental.modules.payment.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * TS1-QRIMG (29/11/2026, owner decision "chỉ để minh họa"): an optional picture of a real bank QR shown on the deposit
 * page instead of the generated DEMO QR. The DEMO rules do not change: no money is taken, the amount and transfer
 * content stay those of the booking, and Staff still records every receipt by hand. The file lives outside Git
 * ({@code DEPOSIT_QR_IMAGE}); a missing, unreadable, oversized or non-PNG/JPEG file is ignored with a warning, so the
 * generated DEMO QR is shown as before and the backend still starts.
 */
@Component
public class DepositQrImage {
    private static final Logger LOGGER = LoggerFactory.getLogger(DepositQrImage.class);
    static final long MAX_BYTES = 2L * 1024 * 1024;

    public record Image(byte[] bytes, String contentType) {}

    private final Image image;

    public DepositQrImage(@Value("${app.deposit-qr-image:}") String location) {
        this.image = load(location);
    }

    /** The configured picture, if one was loaded at startup. */
    public Optional<Image> image() { return Optional.ofNullable(image).map(i -> new Image(i.bytes().clone(), i.contentType())); }

    static Image load(String location) {
        if (location == null || location.isBlank()) return null;
        try {
            Path path = Path.of(location.strip());
            if (!Files.isRegularFile(path)) { LOGGER.warn("DEPOSIT_QR_IMAGE không phải file đọc được; dùng mã QR DEMO."); return null; }
            if (Files.size(path) > MAX_BYTES) { LOGGER.warn("DEPOSIT_QR_IMAGE lớn hơn 2 MB; dùng mã QR DEMO."); return null; }
            byte[] bytes = Files.readAllBytes(path);
            String type = contentType(bytes);
            if (type == null) { LOGGER.warn("DEPOSIT_QR_IMAGE không phải PNG/JPEG; dùng mã QR DEMO."); return null; }
            return new Image(bytes, type);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Không đọc được DEPOSIT_QR_IMAGE ({}); dùng mã QR DEMO.", e.getClass().getSimpleName());
            return null;
        }
    }

    /** PNG or JPEG by their leading bytes, never by the file name. */
    static String contentType(byte[] b) {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (b.length >= 8 && Arrays.equals(Arrays.copyOf(b, 8), png)) return "image/png";
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        return null;
    }
}
