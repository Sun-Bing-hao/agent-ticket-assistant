package com.example.aiticketassistant.domain.shared;

public class ConflictException extends DomainException {
    public ConflictException(String message) {
        super(message);
    }
}
