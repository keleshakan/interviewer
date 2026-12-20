package interviewer.inw.bank;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Catches a question that the model wrote again with a few words changed, which the exact hash cannot see. */
final class NearDuplicates {

    static final double THRESHOLD = 0.75;

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{3,}");

    private NearDuplicates() {
    }

    /** True when the sets of words (3 or more letters or digits, lower case) overlap by at least {@link #THRESHOLD}. */
    static boolean similar(String a, String b) {
        Set<String> first = words(a);
        Set<String> second = words(b);
        if (first.isEmpty() || second.isEmpty()) {
            return false;
        }
        Set<String> common = new HashSet<>(first);
        common.retainAll(second);
        int union = first.size() + second.size() - common.size();
        return (double) common.size() / union >= THRESHOLD;
    }

    static Set<String> words(String text) {
        Set<String> words = new HashSet<>();
        if (text != null) {
            Matcher matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
            while (matcher.find()) {
                words.add(matcher.group());
            }
        }
        return words;
    }
}
