package interviewer.inw.grading;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * Finds the parts of an answer that were copied from the question: runs of {@value #RUN} or more words that also
 * appear, in the same order, in the question or its story. Case and punctuation are ignored. Repeating the question
 * earns nothing, so copied runs are taken out before the answer is graded.
 */
final class CopiedText {

    /** Shorter shared phrases ("the payment service") happen naturally; this many words in a row do not. */
    static final int RUN = 6;
    /** With fewer words of its own than this, an answer that is mostly copied is not graded at all. */
    static final int MIN_OWN_WORDS = 15;
    static final String MARKER = "[repeated from the question]";

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    private CopiedText() {
    }

    /**
     * @param markedAnswer the answer with every copied run replaced by {@link #MARKER}
     */
    record Result(int ownWords, int copiedWords, String markedAnswer) {

        boolean mostlyCopied() {
            return copiedWords > 0 && ownWords < MIN_OWN_WORDS && copiedWords >= ownWords;
        }
    }

    static Result analyze(String answer, String... sources) {
        Set<String> sourceRuns = new HashSet<>();
        for (String source : sources) {
            List<String> words = words(source);
            for (int i = 0; i + RUN <= words.size(); i++) {
                sourceRuns.add(String.join(" ", words.subList(i, i + RUN)));
            }
        }

        List<MatchResult> tokens = WORD.matcher(answer).results().toList();
        List<String> words = tokens.stream().map(token -> token.group().toLowerCase(Locale.ROOT)).toList();
        boolean[] copied = new boolean[words.size()];
        for (int i = 0; i + RUN <= words.size(); i++) {
            if (sourceRuns.contains(String.join(" ", words.subList(i, i + RUN)))) {
                Arrays.fill(copied, i, i + RUN, true);
            }
        }

        // Rebuild the answer, keeping the candidate's own text exactly as written.
        StringBuilder marked = new StringBuilder();
        int copiedWords = 0;
        int textPosition = 0;
        int i = 0;
        while (i < words.size()) {
            if (!copied[i]) {
                i++;
                continue;
            }
            int start = i;
            while (i < words.size() && copied[i]) {
                i++;
            }
            copiedWords += i - start;
            marked.append(answer, textPosition, tokens.get(start).start()).append(MARKER);
            textPosition = tokens.get(i - 1).end();
        }
        marked.append(answer.substring(textPosition));
        return new Result(words.size() - copiedWords, copiedWords, marked.toString());
    }

    private static List<String> words(String text) {
        if (text == null) {
            return List.of();
        }
        return WORD.matcher(text).results().map(token -> token.group().toLowerCase(Locale.ROOT)).toList();
    }
}
