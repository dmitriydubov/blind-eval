package com.example.billing.application;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * String, key, and enum input parsers that fail with {@link BillingException.Kind#INVALID}.
 */
public final class InputValidator {

    private static final int MAX_CODE_LENGTH = 64;
    private static final int MAX_EXTERNAL_REF_LENGTH = 128;
    private static final int MAX_TEXT_LENGTH = 200;
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z0-9][A-Z0-9_-]*$");
    private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]*$");

    private InputValidator() {
    }

    public static String requireCode(String raw, String field) {
        String trimmed = requireBounded(raw, MAX_CODE_LENGTH, field).toUpperCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(trimmed).matches()) {
            throw BillingException.invalid(field);
        }
        return trimmed;
    }

    public static String requireKey(String raw, String field) {
        return requirePatternKey(raw, MAX_CODE_LENGTH, field);
    }

    public static String requireExternalRef(String raw, String field) {
        return requirePatternKey(raw, MAX_EXTERNAL_REF_LENGTH, field);
    }

    public static String requireText(String raw, String field) {
        return requireBounded(raw, MAX_TEXT_LENGTH, field);
    }

    /** Trimmed text of at most 200 characters counted as Unicode code points, so a character outside BMP counts once. */
    public static String requireCodePointText(String raw, String field) {
        String trimmed = trimRequired(raw, field);
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_TEXT_LENGTH) {
            throw BillingException.invalid(field);
        }
        return trimmed;
    }

    /** The trimmed value when it has the format of a service key, otherwise empty. */
    public static Optional<String> asKey(String raw) {
        return Optional.ofNullable(raw).map(String::trim).filter(InputValidator::isKey);
    }

    private static boolean isKey(String trimmed) {
        return trimmed.length() <= MAX_CODE_LENGTH && KEY_PATTERN.matcher(trimmed).matches();
    }

    public static <E extends Enum<E>> E requireEnum(String raw, Class<E> enumType, String field) {
        String normalized = requireBounded(raw, MAX_CODE_LENGTH, field).toUpperCase(Locale.ROOT);
        try {
            return Enum.valueOf(enumType, normalized);
        } catch (IllegalArgumentException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    private static String requirePatternKey(String raw, int maxLength, String field) {
        String trimmed = requireBounded(raw, maxLength, field);
        if (!KEY_PATTERN.matcher(trimmed).matches()) {
            throw BillingException.invalid(field);
        }
        return trimmed;
    }

    static String requireBounded(String raw, int maxLength, String field) {
        String trimmed = trimRequired(raw, field);
        if (trimmed.length() > maxLength) {
            throw BillingException.invalid(field);
        }
        return trimmed;
    }

    private static String trimRequired(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw BillingException.invalid(field);
        }
        return raw.trim();
    }
}
