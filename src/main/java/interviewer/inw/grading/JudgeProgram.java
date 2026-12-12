package interviewer.inw.grading;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Builds a runnable program for a LeetCode-style coding question. The candidate (and the reference solution) write
 * only {@code class Solution}; the model writes a hidden harness, {@code public class Main}, that reads one parameter
 * per input line with the server's {@code Judge} helper, calls the solution and prints the result. This class puts
 * the three into one source file for {@link CodeRunner}.
 */
public final class JudgeProgram {

    /** A top-level type declared public at the start of a line; a second public type would not compile. */
    private static final Pattern TOP_LEVEL_PUBLIC = Pattern.compile(
            "^public\\s+(?=(?:final\\s+|abstract\\s+|sealed\\s+|non-sealed\\s+)*(?:class|record|enum|interface)\\b)",
            Pattern.MULTILINE);

    private static final String JUDGE_SOURCE = loadJudge();

    private JudgeProgram() {
    }

    /**
     * One source file: the imports of both parts, the harness first (so {@code Main} is the class that runs), the
     * solution without top-level {@code public}, then the {@code Judge} helper.
     */
    public static String assemble(String solution, String harness) {
        Set<String> imports = new LinkedHashSet<>();
        imports.add("import java.util.*;");
        String harnessBody = takeImports(harness, imports);
        String solutionBody = TOP_LEVEL_PUBLIC.matcher(takeImports(solution, imports)).replaceAll("");
        return String.join("\n", imports) + "\n\n" + harnessBody.strip() + "\n\n" + solutionBody.strip()
                + "\n\n" + JUDGE_SOURCE;
    }

    /** The {@code Judge} methods, for the prompt that asks the model for a harness. */
    public static String describe() {
        return """
                Judge.readInt(), Judge.readLong(), Judge.readDouble(), Judge.readBoolean(), Judge.readString(),
                Judge.readIntArray() (int[]), Judge.readLongArray(), Judge.readStringArray() (String[]),
                Judge.readIntList() (List<Integer>), Judge.readIntMatrix() (int[][]), Judge.readCharMatrix() (char[][]):
                each reads the next input line. Judge.print(result) prints any result: numbers, booleans, strings,
                arrays, nested arrays and lists.""";
    }

    private static String takeImports(String code, Set<String> imports) {
        if (code == null) {
            return "";
        }
        StringBuilder rest = new StringBuilder();
        for (String line : code.split("\\R", -1)) {
            String trimmed = line.strip();
            if (trimmed.startsWith("import ") && trimmed.endsWith(";")) {
                imports.add(trimmed);
            } else if (!trimmed.startsWith("package ")) {
                rest.append(line).append('\n');
            }
        }
        return rest.toString();
    }

    private static String loadJudge() {
        try (InputStream in = JudgeProgram.class.getResourceAsStream("/judge/Judge.java.txt")) {
            if (in == null) {
                throw new IllegalStateException("Missing resource /judge/Judge.java.txt");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
