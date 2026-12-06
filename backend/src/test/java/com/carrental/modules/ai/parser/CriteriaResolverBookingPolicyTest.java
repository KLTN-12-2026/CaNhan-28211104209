package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CriteriaResolverBookingPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "Nếu trả xe trước hai ngày thì đơn của mình có được giảm tiền không?",
        "Đơn của mình hủy trước ngày nhận có mất phí không?",
        "Nếu thay đổi điểm nhận thì đơn của tôi có bị tính phí không?",
        "Đơn của mình có được hoàn cọc khi trả sớm không?",
        "Chính sách hoàn tiền cho đơn của tôi là gì?",
        "Hủy đơn của mình trước giờ nhận được không?"
    })
    void recognizesPolicy(String text) {
        assertTrue(CriteriaResolver.asksBookingPolicy(text));
        assertFalse(CriteriaResolver.asksToLookUpOwnBooking(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Đơn của tôi đã duyệt chưa?", "Đơn mình bao nhiêu tiền vậy?",
        "Xem giúp đơn số 4521", "đơn thuê xe cuối tuần này của mình được duyệt chưa",
        "đơn của tôi còn bao lâu nữa", "Hủy đơn giúp mình",
        "Đổi ngày trả trong đơn của tôi sang 17/01/2027 giúp được không?",
        "Đơn của mình đã hoàn tiền chưa?", "Kiểm tra phí trong đơn của mình",
        "Đơn của tôi đã bị trừ phí bao nhiêu?", "Tìm xe tự động cho ba người"
    })
    void doesNotExemptFactsOrActions(String text) {
        assertFalse(CriteriaResolver.asksBookingPolicy(text));
    }
}
