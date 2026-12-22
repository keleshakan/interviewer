package interviewer.inw.learning;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Identifies a question by its text, so the same question missed twice is one review item. The formula is the one of
 * the question bank's content hash, copied here because this package must not depend on the bank; a test in the bank
 * package compares the two so they cannot drift apart.
 */
public final class QuestionFingerprint {

    private QuestionFingerprint() {
    }

    public static String of(String scenario, String code, String question) {
        return sha256(normalize(scenario) + "\n" + normalize(code) + "\n" + normalize(question));
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
