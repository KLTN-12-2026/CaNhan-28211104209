package com.carrental.modules.payment.service;

import com.carrental.modules.booking.service.BookingService;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QR-PROBE R3: deterministic regression for the content of the deposit QR PNG.
 *
 * <p>The PNG content is checked with ZXing's PURE_BARCODE mode, which reads a machine-generated, unrotated,
 * margin-bounded code directly. The default detector (finder-pattern search) of ZXing 3.5.3 cannot find the code in
 * about 0.7-0.8% of these images (UUID v4 sweeps of 3000, seeds 20261111 and 7). That is a detector limit, not an
 * encoder defect, and it says nothing about scanning with a real camera, which is NOT VERIFIED here.
 */
public class QrGeneratorRegressionTest {
    /** Booking id whose payload the default detector of ZXing 3.5.3 could not find (made the HTTP test flaky). */
    static final String KNOWN_ID = "d6d7f869-f806-4ad3-b079-c401f7bcd817";
    static final String KNOWN_PAYLOAD = "KDRIVE_DEMO|KDD6D7F869F8064AD3B079C401F7BCD817|390000";
    /** Control payload the default detector reads, so the two decoders are compared on a readable image too. */
    static final String CONTROL_PAYLOAD = "KDRIVE_DEMO|KD0123456789ABCDEF0123456789ABCDEF|390000";

    /** Decodes a machine-generated QR PNG with PURE_BARCODE and returns the text. */
    public static String pureDecode(byte[] png) throws Exception {
        var hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        hints.put(DecodeHintType.PURE_BARCODE, Boolean.TRUE);
        return new MultiFormatReader().decode(bitmap(png), hints).getText();
    }

    static String defaultDecode(byte[] png) throws Exception {
        return new MultiFormatReader().decode(bitmap(png)).getText();
    }

    static BinaryBitmap bitmap(byte[] png) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(image, "bytes must be a readable image");
        return new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
    }

    static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test
    void requestCodeKnownAnswer() {
        assertEquals("KDD6D7F869F8064AD3B079C401F7BCD817", BookingService.requestCode(KNOWN_ID));
    }

    @Test
    void knownHardPayloadIsEncodedStablyAndReadByPureDecoderOnly() throws Exception {
        byte[] png = QrGenerator.generatePng(KNOWN_PAYLOAD, 300);
        // Baseline of the pinned encoder and ZXing 3.5.3; a dependency upgrade may change it with new evidence.
        assertEquals(471, png.length);
        assertEquals("50c1fa7fca72172dba63bde03c70f62cfee980325aad66635006e4ff4c0ae3a8", sha256(png));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(300, image.getWidth());
        assertEquals(300, image.getHeight());
        // The old oracle (default detector) fails on this input in ZXing 3.5.3; this documents the detector limit
        // and is not a requirement that the detector must keep failing after an upgrade.
        assertThrows(NotFoundException.class, () -> defaultDecode(png));
        // The new oracle reads the exact payload on the same input.
        assertEquals(KNOWN_PAYLOAD, pureDecode(png));
    }

    @Test
    void controlPayloadIsReadByBothDecoders() throws Exception {
        byte[] png = QrGenerator.generatePng(CONTROL_PAYLOAD, 300);
        assertEquals(CONTROL_PAYLOAD, defaultDecode(png));
        assertEquals(CONTROL_PAYLOAD, pureDecode(png));
    }

    @Test
    void everyKnownHardPayloadIsReadExactlyByPureDecoder() throws Exception {
        List<String> payloads;
        try (InputStream in = getClass().getResourceAsStream("/qr/hard-payloads.txt")) {
            assertNotNull(in, "hard-payloads.txt must be on the test classpath");
            payloads = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                .map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        }
        assertEquals(45, payloads.size(), "the probe recorded 45 distinct hard payloads");
        long started = System.nanoTime();
        for (String payload : payloads) {
            assertTrue(payload.startsWith("KDRIVE_DEMO|KD") && payload.endsWith("|390000"), payload);
            assertEquals(payload, pureDecode(QrGenerator.generatePng(payload, 300)), payload);
        }
        System.out.println("qr_hard_payloads count=" + payloads.size() + " millis=" + (System.nanoTime() - started) / 1_000_000);
    }

    @Test
    void blankImageIsNotDecoded() throws Exception {
        var blank = new BufferedImage(300, 300, BufferedImage.TYPE_BYTE_BINARY);
        var g = blank.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 300, 300);
        g.dispose();
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(blank, "PNG", out));
        assertThrows(NotFoundException.class, () -> pureDecode(out.toByteArray()));
    }
}
