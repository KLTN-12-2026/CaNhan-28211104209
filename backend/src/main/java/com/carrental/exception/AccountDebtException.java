package com.carrental.exception;
import org.springframework.http.HttpStatus;
public class AccountDebtException extends DomainException {
    public AccountDebtException(String message) { super(HttpStatus.CONFLICT, message); }
}
