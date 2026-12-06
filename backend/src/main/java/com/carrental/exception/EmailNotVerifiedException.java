package com.carrental.exception;

import org.springframework.http.HttpStatus;

public class EmailNotVerifiedException extends DomainException {
    public static final String CODE = "EMAIL_NOT_VERIFIED";
    public EmailNotVerifiedException() {
        super(HttpStatus.FORBIDDEN, "Bạn cần xác thực email trước khi dùng chức năng này.");
    }
}
