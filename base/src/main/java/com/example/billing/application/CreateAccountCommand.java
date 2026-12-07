package com.example.billing.application;

public record CreateAccountCommand(
        String externalRef,
        String name
) {
}
