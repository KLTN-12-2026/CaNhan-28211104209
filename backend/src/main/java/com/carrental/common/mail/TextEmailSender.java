package com.carrental.common.mail;

/** Plain text delivery shared by transactional notifications. Never logs recipient or body. */
@FunctionalInterface
public interface TextEmailSender {
    void send(String recipient, String subject, String body);
}
