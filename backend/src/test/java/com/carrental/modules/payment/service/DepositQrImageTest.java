package com.carrental.modules.payment.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TS1-QRIMG: the optional illustration is read once; anything unusable falls back to the generated DEMO QR. */
class DepositQrImageTest {
    @TempDir Path dir;

    @Test
    void aPngOrJpegFileIsServedWithItsTypeFromItsBytes() throws Exception {
        byte[] png = QrGenerator.generatePng("SYNTHETIC", 120);
        var image = new DepositQrImage(Files.write(dir.resolve("qr.dat"), png).toString()).image().orElseThrow();
        assertArrayEquals(png, image.bytes());
        assertEquals("image/png", image.contentType());
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};
        assertEquals("image/jpeg", new DepositQrImage(Files.write(dir.resolve("qr.png"), jpeg).toString()).image().orElseThrow().contentType());
    }

    @Test
    void aServedPictureCannotBeChangedByItsCaller() throws Exception {
        var illustration = new DepositQrImage(Files.write(dir.resolve("qr.png"), QrGenerator.generatePng("SYNTHETIC", 120)).toString());
        illustration.image().orElseThrow().bytes()[0] = 0;
        assertEquals("image/png", illustration.image().orElseThrow().contentType());
        assertEquals((byte) 0x89, illustration.image().orElseThrow().bytes()[0]);
    }

    @Test
    void nothingUsableMeansTheDemoQr() throws Exception {
        assertTrue(new DepositQrImage("").image().isEmpty());
        assertTrue(new DepositQrImage("   ").image().isEmpty());
        assertTrue(new DepositQrImage(null).image().isEmpty());
        assertTrue(new DepositQrImage(dir.resolve("missing.png").toString()).image().isEmpty());
        assertTrue(new DepositQrImage(dir.toString()).image().isEmpty(), "a folder is not a picture");
        assertTrue(new DepositQrImage(Files.writeString(dir.resolve("qr.png"), "not a picture").toString()).image().isEmpty());
        assertTrue(new DepositQrImage(Files.write(dir.resolve("empty.png"), new byte[0]).toString()).image().isEmpty());
        byte[] big = new byte[(int) DepositQrImage.MAX_BYTES + 1];
        System.arraycopy(QrGenerator.generatePng("SYNTHETIC", 120), 0, big, 0, 8);
        assertTrue(new DepositQrImage(Files.write(dir.resolve("big.png"), big).toString()).image().isEmpty());
    }
}
