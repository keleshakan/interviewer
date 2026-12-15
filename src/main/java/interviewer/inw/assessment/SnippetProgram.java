package interviewer.inw.assessment;

import interviewer.inw.grading.SourceGuard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the code snippet of a multiple-choice question into a program {@code CodeRunner} can run, and reads what an
 * answer claims the program does. Pure text work; {@link SnippetVerifier} runs the program.
 */
final class SnippetProgram {

    /** What an answer claims, or what a run did: a compile error, an exception (simple class name) or output. */
    enum Kind { COMPILE_ERROR, EXCEPTION, OUTPUT }

    record Outcome(Kind kind, String value) {
    }

    /**
     * @param wrapped the snippet was only statements and runs inside our own {@code main}; whether it compiles then
     *                says little about the snippet as the question shows it
     */
    record Program(String source, boolean wrapped) {
    }

    /** Models often forget imports; these cover what snippets use. */
    private static final List<String> DEFAULT_IMPORTS = List.of("import java.util.*;", "import java.util.function.*;",
            "import java.util.stream.*;", "import java.util.concurrent.*;", "import java.util.concurrent.atomic.*;",
            "import java.math.*;");

    /** Annotations that compile without any library; Spring or JPA annotations do not. */
    private static final Set<String> PLAIN_ANNOTATIONS = Set.of("Override", "FunctionalInterface", "SuppressWarnings",
            "SafeVarargs", "Deprecated");

    private static final Set<String> SQL_WORDS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "WITH",
            "ALTER");

    private static final List<String> NONDETERMINISTIC = List.of("Thread", "Executor", "CompletableFuture",
            "parallelStream", ".parallel()", "Random", "Math.random", "ThreadLocalRandom", "UUID", "currentTimeMillis",
            "nanoTime", ".now(", "System.in", "hashCode()", "identityHashCode", "wait(", "notify");
    /**
     * Also skipped: the unordered immutable collections (their iteration order changes between JVM runs), assert
     * (off without -ea, so the output depends on a flag) and main's args (empty here, but the question may assume
     * values).
     */
    private static final List<Pattern> NONDETERMINISTIC_PATTERNS = List.of(
            Pattern.compile("\\b(?:Set|Map)\\.(?:of|ofEntries|copyOf)\\b"), Pattern.compile("\\bassert\\b"));
    private static final Pattern ARGS = Pattern.compile("\\bargs\\b");
    private static final Pattern ARGS_DECLARATION = Pattern.compile("String\\s*(?:\\[\\s*]|\\.\\.\\.)\\s*args\\b");

    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.]+(?:\\.\\*)?)\\s*;\\s*$");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+[\\w.]+\\s*;\\s*$");
    /** An annotation; "user@example.com" in a string is not one (a letter comes before the @). */
    private static final Pattern ANNOTATION = Pattern.compile("(?<![\\w@])@\\s*([A-Za-z_][\\w.]*)");
    private static final Pattern MAIN = Pattern.compile("\\bstatic\\s+void\\s+main\\s*\\(");
    /** Same idea as JudgeProgram.TOP_LEVEL_PUBLIC: a type declared public at the start of a line. */
    private static final Pattern TOP_LEVEL_PUBLIC = Pattern.compile(
            "^public\\s+(?=(?:final\\s+|abstract\\s+|sealed\\s+|non-sealed\\s+|static\\s+)*"
                    + "(?:class|record|enum|interface)\\b)", Pattern.MULTILINE);
    private static final Pattern TOP_LEVEL_TYPE = Pattern.compile(
            "^(?:(?:final|abstract|sealed|non-sealed|static|strictfp)\\s+)*(?:class|record|enum|interface)\\s+\\w+",
            Pattern.MULTILINE);
    private static final Pattern ANY_TYPE = Pattern.compile("\\b(?:class|record|enum|interface)\\s+[A-Z]\\w*");
    /** A method declaration: a return type, a name and parameters, then a body. */
    private static final Pattern METHOD = Pattern.compile(
            "^\\s*(?:(?:public|private|protected|static|final|synchronized|abstract|default)\\s+)*(?:<[^>]+>\\s+)?"
                    + "([\\w.]+(?:<[^;(){}=]*>)?(?:\\[\\])*)\\s+(\\w+)\\s*\\([^;{}=]*\\)\\s*"
                    + "(?:throws\\s+[\\w.,\\s]+)?\\{",
            Pattern.MULTILINE);
    private static final Set<String> NOT_A_RETURN_TYPE = Set.of("return", "new", "else", "throw", "case", "yield");
    private static final Set<String> NOT_A_METHOD_NAME = Set.of("if", "for", "while", "switch", "catch",
            "synchronized", "try");

    private static final Pattern COMPILE_ERROR = Pattern.compile(
            "compil\\w*(?:-time)?\\s+(?:error|fail)|compiler\\s+error|(?:not|n't|fails\\s+to|unable\\s+to)\\s+compile",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXCEPTION = Pattern.compile("\\b(?:[\\w$]+\\.)*([A-Z]\\w*(?:Exception|Error))\\b");
    private static final Pattern OUTPUT_PREFIX = Pattern.compile(
            "^(?:it\\s+prints|prints|output\\s*:|the\\s+output\\s+is)\\s*:?\\s*", Pattern.CASE_INSENSITIVE);

    private SnippetProgram() {
    }

    /** The program to compile, or empty when the snippet cannot be run on its own. */
    static Optional<Program> build(String code) {
        if (code == null || code.isBlank() || looksLikeSql(code) || SourceGuard.violation(code).isPresent()) {
            return Optional.empty();
        }
        Matcher annotation = ANNOTATION.matcher(code);
        while (annotation.find()) {
            if (!PLAIN_ANNOTATIONS.contains(annotation.group(1))) {
                return Optional.empty();
            }
        }
        List<String> imports = new ArrayList<>(DEFAULT_IMPORTS);
        StringBuilder body = new StringBuilder();
        for (String line : code.stripIndent().split("\\R", -1)) {
            Matcher importLine = IMPORT.matcher(line);
            if (importLine.matches()) {
                if (!importLine.group(2).startsWith("java.")) {
                    return Optional.empty();
                }
                imports.add(line.strip());
            } else if (!PACKAGE.matcher(line).matches()) {
                body.append(line).append('\n');
            }
        }
        String header = String.join("\n", imports) + "\n\n";
        String snippet = body.toString().strip();

        Matcher main = MAIN.matcher(snippet);
        if (main.find()) {
            String withoutPublic = TOP_LEVEL_PUBLIC.matcher(snippet).replaceAll("");
            Matcher mainAgain = MAIN.matcher(withoutPublic);
            mainAgain.find();
            int declaringType = -1;
            Matcher type = TOP_LEVEL_TYPE.matcher(withoutPublic);
            while (type.find() && type.start() < mainAgain.start()) {
                declaringType = type.start();
            }
            if (declaringType < 0) {
                return Optional.empty();
            }
            return Optional.of(new Program(header + withoutPublic.substring(0, declaringType) + "public "
                    + withoutPublic.substring(declaringType) + "\n", false));
        }
        if (ANY_TYPE.matcher(snippet).find() || declaresMethod(snippet)) {
            // A type or a method without main: nothing says what to call.
            return Optional.empty();
        }
        return Optional.of(new Program(header + "public class Main {\n"
                + "    public static void main(String[] args) throws Exception {\n"
                + snippet.indent(8) + "    }\n}\n", true));
    }

    /**
     * True when the output may differ between runs or from what the question assumes (threads, randomness, time,
     * identity hashes, input, unordered collections, assert, main's args).
     */
    static boolean nondeterministic(String code) {
        if (code == null) {
            return false;
        }
        if (NONDETERMINISTIC.stream().anyMatch(code::contains)
                || NONDETERMINISTIC_PATTERNS.stream().anyMatch(p -> p.matcher(code).find())) {
            return true;
        }
        // args used anywhere but in main's own declaration.
        return ARGS.matcher(code).results().count() > ARGS_DECLARATION.matcher(code).results().count();
    }

    /** What an answer claims the code does. */
    static Outcome expected(String answerText) {
        String text = answerText == null ? "" : answerText.strip();
        if (COMPILE_ERROR.matcher(text).find()) {
            return new Outcome(Kind.COMPILE_ERROR, null);
        }
        Matcher exception = EXCEPTION.matcher(text);
        if (exception.find()) {
            return new Outcome(Kind.EXCEPTION, exception.group(1));
        }
        String output = OUTPUT_PREFIX.matcher(text).replaceFirst("").strip();
        while (output.length() >= 2 && isQuote(output.charAt(0))
                && output.charAt(output.length() - 1) == output.charAt(0)) {
            output = output.substring(1, output.length() - 1).strip();
        }
        return new Outcome(Kind.OUTPUT, normalize(output));
    }

    /** Every run of whitespace (line breaks too) as one space, so "1\n2" and "1 2" compare equal. */
    static String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'' || c == '`';
    }

    private static boolean looksLikeSql(String code) {
        String firstWord = code.strip().split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
        return SQL_WORDS.contains(firstWord);
    }

    private static boolean declaresMethod(String snippet) {
        Matcher method = METHOD.matcher(snippet);
        while (method.find()) {
            if (!NOT_A_RETURN_TYPE.contains(method.group(1)) && !NOT_A_METHOD_NAME.contains(method.group(2))) {
                return true;
            }
        }
        return false;
    }
}
