package interviewer.inw.bank;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * The fingerprint that makes a question unique in the bank. It ignores case and spacing, so the same question
 * written twice with different line breaks counts once. It has no level in it: a question is one question.
 */
final class ContentHash {

    private ContentHash() {
    }

    /** Lower case, every run of whitespace as one space, no space at either end; null becomes empty. */
    static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    static String multipleChoice(String scenario, String code, String question) {
        return sha256(normalize(scenario) + "\n" + normalize(code) + "\n" + normalize(question));
    }

    static String coding(String title, String description) {
        return sha256(normalize(title) + "\n" + normalize(description));
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
