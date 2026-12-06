package com.carrental.modules.auth.service;

import com.carrental.exception.EmailNotVerifiedException;

import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class EmailVerificationErrors {
    @ExceptionHandler(EmailNotVerifiedException.class)
    ResponseEntity<?> emailNotVerified(EmailNotVerifiedException error) {
        return ResponseEntity.status(error.status).body(Map.of(
            "message", error.getMessage(), "code", EmailNotVerifiedException.CODE));
    }
}
