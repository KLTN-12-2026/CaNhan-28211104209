package com.carrental.modules.payment;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

/**
 * RT-QRREAL (owner decision 03/12/2026): the QR deposit is a real payment channel. Messages, history notes and contract
 * clauses of the payment, booking, operation and contract modules carry no demo or simulation wording. Internal names
 * (DEMO_QR_MANUAL, demo-qr-manual-*, KDRIVE_DEMO payload, the `demo` flag) and log lines are not shown to users and stay.
 */
class QrRealWordingTest {
    static final Path MODULES = Path.of("src/main/java/com/carrental/modules");
    static final Pattern QUOTED = Pattern.compile("\"([^\"\\\\]|\\\\.)*\"");
    static final Pattern DEMO_WORDING = Pattern.compile("QR DEMO|DEMO BANK|Demo Receiver|giả lập|Mô phỏng|chuyển tiền thật|thu tiền thật");

    static List<String> hits(String file, List<String> lines) {
        var found = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.contains("LOGGER.")) continue;
            var m = QUOTED.matcher(line);
            while (m.find()) if (DEMO_WORDING.matcher(m.group()).find()) found.add(file + ":" + (i + 1));
        }
        return found;
    }

    @Test
    void userFacingStringsOfThePaymentFlowsCarryNoDemoWording() throws Exception {
        var found = new ArrayList<String>();
        for (String module : List.of("payment", "booking", "operation", "contract")) {
            try (Stream<Path> files = Files.walk(MODULES.resolve(module))) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList())
                    found.addAll(hits(f.toString(), Files.readAllLines(f)));
            }
        }
        assertEquals(List.of(), found);
    }

    @Test
    void theCheckCatchesTheOldWordingAndIgnoresInternalNamesAndLogs() {
        assertEquals(List.of("x:1", "x:2", "x:3"), hits("x", List.of(
            "throw conflict(\"Chỉ áp dụng cho QR DEMO.\");",
            "String s = \"Mô phỏng — Không chuyển tiền thật\";",
            "c.add(\"trong chế độ thử nghiệm không chuyển tiền thật.\");")));
        assertEquals(List.of(), hits("x", List.of(
            "if (\"DEMO_QR_MANUAL\".equals(m))",
            "return \"KDRIVE_DEMO|\" + code;",
            "LOGGER.warn(\"Không đọc được DEPOSIT_QR_IMAGE; dùng mã QR DEMO.\");",
            "// comment about QR DEMO")));
    }
}
