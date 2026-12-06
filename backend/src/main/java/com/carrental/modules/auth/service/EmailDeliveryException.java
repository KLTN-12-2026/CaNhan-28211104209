package com.carrental.modules.auth.service;

import com.carrental.exception.DomainException;
import org.springframework.http.HttpStatus;

public class EmailDeliveryException extends DomainException {
    public EmailDeliveryException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, "Không thể gửi mã xác thực. Vui lòng thử gửi lại.");
    }
}
