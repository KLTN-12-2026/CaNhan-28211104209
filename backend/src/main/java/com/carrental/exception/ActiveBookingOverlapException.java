package com.carrental.exception;

import org.springframework.http.HttpStatus;

public class ActiveBookingOverlapException extends DomainException {
    public ActiveBookingOverlapException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
