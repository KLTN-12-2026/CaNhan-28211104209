package com.carrental.modules.operation.service;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.text.NumberFormat;
import java.util.Locale;
final class MailDisplay {
    private MailDisplay() {}
    static String time(Instant value) { return DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(value); }
    static String date(LocalDate value) { return value.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")); }
    static String money(Number value) { return NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(value)+" VND"; }
}
