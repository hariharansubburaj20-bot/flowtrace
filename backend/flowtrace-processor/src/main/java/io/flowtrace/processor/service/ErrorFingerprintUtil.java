package io.flowtrace.processor.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.stream.Collectors;

public final class ErrorFingerprintUtil {

    private ErrorFingerprintUtil() {
    }

    public static String compute(String serviceName, String exceptionClass, String stackTrace) {
        if (exceptionClass == null || exceptionClass.isBlank()) {
            return null;
        }
        String topFrames = "";
        if (stackTrace != null && !stackTrace.isBlank()) {
            topFrames = Arrays.stream(stackTrace.split("\\R"))
                    .map(String::trim)
                    .filter(line -> line.startsWith("at "))
                    .limit(3)
                    .collect(Collectors.joining("|"));
        }
        String basis = (serviceName != null ? serviceName : "") + "::" + exceptionClass + "::" + topFrames;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(basis.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
