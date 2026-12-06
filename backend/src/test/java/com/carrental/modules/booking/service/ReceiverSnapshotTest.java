package com.carrental.modules.booking.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** RT-QRREAL (03/12/2026): QR transfer details carry the configured receiving account, never a made-up demo account. */
class ReceiverSnapshotTest {
    static final List<String> DEMO_WORDING = List.of("Mô phỏng", "Không chuyển tiền thật", "DEMO", "Demo", "0000000000");

    @Test
    void configuredAccountIsPrintedWithAmountAndTransferContent() {
        String s = BookingService.receiverSnapshot("REQ-1", 390000, "Đà Nẵng", "Khách A", " Cong ty KDrive ", "BIDV", "1234567890");
        assertEquals(String.join("\n", "Mã yêu cầu: REQ-1", "Số tiền: 390000 VND", "Chi nhánh nhận: Đà Nẵng",
            "Tên người nhận: Cong ty KDrive", "Ngân hàng: BIDV", "Số tài khoản: 1234567890", "Nội dung chuyển khoản: REQ-1 Khách A"), s);
        for (String old : DEMO_WORDING) assertFalse(s.contains(old), old);
    }

    @Test
    void withoutConfigurationTheCustomerIsPointedToTheQrPicture() {
        for (String blank : new String[] {null, "", "   "}) {
            String s = BookingService.receiverSnapshot("REQ-2", 600000, "Huế", "Khách B", blank, blank, blank);
            assertTrue(s.contains("Tài khoản nhận: theo mã QR ở trên"), s);
            assertFalse(s.contains("Tên người nhận") || s.contains("Ngân hàng") || s.contains("Số tài khoản"), s);
            assertTrue(s.endsWith("Nội dung chuyển khoản: REQ-2 Khách B"), s);
            for (String old : DEMO_WORDING) assertFalse(s.contains(old), old);
        }
    }

    @Test
    void aPartialConfigurationPrintsOnlyWhatIsSet() {
        String s = BookingService.receiverSnapshot("REQ-3", 1, "Đà Nẵng", "C", null, "BIDV", "");
        assertTrue(s.contains("Ngân hàng: BIDV"), s);
        assertFalse(s.contains("Tên người nhận") || s.contains("Số tài khoản") || s.contains("theo mã QR"), s);
    }
}
