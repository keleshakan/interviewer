package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.SnippetProgram.Kind;
import interviewer.inw.assessment.SnippetProgram.Outcome;
import interviewer.inw.assessment.SnippetProgram.Program;
import interviewer.inw.grading.CodeRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks the answer key of a code question by running its snippet: the small model sometimes traces code wrongly.
 * Only strong evidence counts; anything uncertain (the snippet needs context, the answer describes the output in
 * words or hedges, the run differs between two tries, our wrapping may have changed the result) is SKIPPED rather
 * than flagged.
 */
final class SnippetVerifier {

    private static final Logger log = LoggerFactory.getLogger(SnippetVerifier.class);

    /** The kinds whose answers say what running the code does. */
    static final Set<String> KINDS = Set.of("predict the output", "trace a value", "compile or run outcome");

    private static final String TRACE_A_VALUE = "trace a value";
    private static final String COMPILE_OR_RUN = "compile or run outcome";

    /** Object.toString() of an object without its own: the hash differs between runs and machines. */
    private static final Pattern IDENTITY_HASH = Pattern.compile("@[0-9a-f]{5,}");
    private static final Pattern UNCAUGHT = Pattern.compile("^Exception in thread \"main\" ([\\w.$]+)");
    private static final Pattern LINE_PREFIX = Pattern.compile("^Line \\d+: ");
    /**
     * Compile errors that come from running a snippet out of its context (missing classes or imports, statements
     * wrapped in our main, our file name, an older language level), so they say nothing about the question.
     */
    private static final List<Pattern> WRAPPING_ARTEFACTS = List.of(
            Pattern.compile("cannot find symbol"), Pattern.compile("package .* does not exist"),
            Pattern.compile("is ambiguous"), Pattern.compile("class, interface, enum, or record expected"),
            Pattern.compile("should be declared in a file named"), Pattern.compile("unexpected return value"),
            Pattern.compile("illegal start of expression"), Pattern.compile("illegal start of type"),
            Pattern.compile("<identifier> expected"), Pattern.compile("not allowed here"),
            Pattern.compile("cannot be referenced from a static context"),
            Pattern.compile("already defined in method main"), Pattern.compile("reached end of file while parsing"),
            Pattern.compile("preview feature"), Pattern.compile("not supported in -source"));
    /** A key that hedges: the run shows one result, but the question may be about what could happen. */
    private static final Pattern HEDGED = Pattern.compile(
            "\\b(order|guarantee\\w*|unpredictable|random\\w*|may|might|depends|var(y|ies)|undefined|deterministic"
                    + "|either)\\b", Pattern.CASE_INSENSITIVE);
    /** An answer that speaks of a failure without naming the exception. */
    private static final Pattern ERROR_WORDING = Pattern.compile(
            "exception|throw|crash|error|fail|terminat|abort|halt", Pattern.CASE_INSENSITIVE);
    /** A compile-error key about imports or unknown names: our default imports may be what made it compile. */
    private static final Pattern IMPORT_WORDING = Pattern.compile("import|cannot find symbol",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PRINT_CALL = Pattern.compile("System\\.out\\.print(?:ln|f)?\\s*\\(");
    /** Where a simple exception name in an answer is looked up. */
    private static final List<String> EXCEPTION_PACKAGES = List.of("java.lang", "java.util", "java.util.concurrent",
            "java.io", "java.time", "java.time.format", "java.math");

    private static final int MAX_OUTPUT_IN_PROBLEM = 80;
    private static final int MAX_MESSAGE_IN_PROBLEM = 100;

    enum Status { MATCH, MISMATCH, SKIPPED }

    /**
     * @param actual           what running the code did (output, exception name or compile error), null if SKIPPED
     * @param problem          for MISMATCH, the line for the rewrite prompt (at most 200 characters)
     * @param wrongAnswerIndex the wrong answer that matches the actual result, or -1
     * @param explanation      for MISMATCH, a true explanation if a wrong answer is swapped in as the correct one
     */
    record Verdict(Status status, String actual, String problem, int wrongAnswerIndex, String explanation) {

        static final Verdict SKIPPED = new Verdict(Status.SKIPPED, null, null, -1, null);
    }

    /** What a run did; {@code lastLine} is the last non-empty output line, for "trace a value". */
    private record Actual(Kind kind, String value, String lastLine) {
    }

    /** The question being checked, with its program and what its key claims. */
    private record Check(LlmMultipleChoice question, Program program, Outcome correct) {

        List<LlmWrongAnswer> wrong() {
            return question.wrongAnswers();
        }
    }

    private final CodeRunner codeRunner;

    SnippetVerifier(CodeRunner codeRunner) {
        this.codeRunner = codeRunner;
    }

    /** @param kindName the kind the plan gave the question (not the model's own {@code kind} field) */
    Verdict verify(String kindName, LlmMultipleChoice q) {
        if (!KINDS.contains(kindName)) {
            return skipped(q, "kind " + kindName);
        }
        if (codeRunner == null || !codeRunner.isAvailable()) {
            return skipped(q, "no Java compiler");
        }
        if (q.correctAnswer() == null || q.wrongAnswers() == null) {
            return skipped(q, "incomplete question");
        }
        if (HEDGED.matcher(q.correctAnswer()).find()) {
            return skipped(q, "the correct answer hedges");
        }
        Optional<Program> program = SnippetProgram.build(q.code());
        if (program.isEmpty()) {
            return skipped(q, "the snippet cannot run on its own");
        }
        if (SnippetProgram.nondeterministic(q.code())) {
            return skipped(q, "the result may differ between runs");
        }
        CodeRunner.Execution execution;
        try {
            execution = codeRunner.execute(program.get().source(), List.of("", ""));
        } catch (RuntimeException e) {
            log.debug("Running the snippet of \"{}\" failed", q.question(), e);
            return skipped(q, "the run failed");
        }
        Actual actual = actual(execution);
        if (actual == null) {
            return skipped(q, "no reliable result");
        }
        Check check = new Check(q, program.get(), SnippetProgram.expected(q.correctAnswer()));
        Verdict verdict = kindName.equals(COMPILE_OR_RUN)
                ? compareOutcome(actual, check)
                : compareOutput(actual, check, kindName.equals(TRACE_A_VALUE));
        if (verdict.status() == Status.MISMATCH) {
            log.info("Snippet check MISMATCH for \"{}\": {}", shorten(q.question()), verdict.problem());
        } else if (verdict.status() == Status.SKIPPED) {
            log.debug("Snippet check skipped for \"{}\": the answers do not say what this run did",
                    shorten(q.question()));
        }
        return verdict;
    }

    /** "predict the output" and "trace a value": the answers are output or values. */
    private static Verdict compareOutput(Actual actual, Check check, boolean trace) {
        Outcome correct = check.correct();
        return switch (actual.kind()) {
            // A compile error here may be ours (missing context); these kinds don't ask about compiling.
            case COMPILE_ERROR -> Verdict.SKIPPED;
            case EXCEPTION -> {
                if (correct.kind() == Kind.EXCEPTION) {
                    yield compareExceptions(actual, check);
                }
                // A key may describe the crash in words ("throws an exception"); a plain value may not.
                boolean plainOutput = correct.kind() == Kind.OUTPUT
                        && !ERROR_WORDING.matcher(check.question().correctAnswer()).find();
                yield plainOutput || namesActualException(actual, check) ? throwsMismatch(actual, check)
                        : Verdict.SKIPPED;
            }
            case OUTPUT -> {
                List<String> candidates = trace && actual.lastLine() != null
                        ? List.of(actual.value(), actual.lastLine()) : List.of(actual.value());
                if (correct.kind() == Kind.OUTPUT && candidates.contains(correct.value())) {
                    yield match(correct.value());
                }
                if (correct.kind() == Kind.COMPILE_ERROR && !compileClaimRefutable(check)) {
                    yield Verdict.SKIPPED;
                }
                // What is printed may not be the value the question asks for.
                if (trace && !printsWhatTheQuestionAsks(check.question())) {
                    yield Verdict.SKIPPED;
                }
                for (String candidate : candidates) {
                    int index = indexOf(check.wrong(), new Outcome(Kind.OUTPUT, candidate));
                    if (index >= 0) {
                        yield printsMismatch(candidate, index);
                    }
                }
                yield Verdict.SKIPPED;
            }
        };
    }

    /** "compile or run outcome": the answers mix a compile error, an exception and output. */
    private static Verdict compareOutcome(Actual actual, Check check) {
        Outcome correct = check.correct();
        return switch (actual.kind()) {
            case COMPILE_ERROR -> {
                if (correct.kind() == Kind.COMPILE_ERROR) {
                    yield match(actual.value());
                }
                if (WRAPPING_ARTEFACTS.stream().anyMatch(p -> p.matcher(actual.value()).find())) {
                    yield Verdict.SKIPPED;
                }
                String message = cut(actual.value(), MAX_MESSAGE_IN_PROBLEM);
                yield new Verdict(Status.MISMATCH, actual.value(),
                        "the correct answer is wrong: this code does not compile (" + message + ")",
                        indexOf(check.wrong(), new Outcome(Kind.COMPILE_ERROR, null)),
                        "This code does not compile: " + message + ".");
            }
            case EXCEPTION -> {
                if (correct.kind() == Kind.COMPILE_ERROR) {
                    yield compilesMismatch(check, new Outcome(Kind.EXCEPTION, actual.value()),
                            "Running this code throws " + actual.value() + ".", actual);
                }
                if (correct.kind() == Kind.EXCEPTION) {
                    yield compareExceptions(actual, check);
                }
                // The correct answer may describe the crash in words; only a wrong answer naming it is evidence.
                yield namesActualException(actual, check) ? throwsMismatch(actual, check) : Verdict.SKIPPED;
            }
            case OUTPUT -> {
                if (correct.kind() == Kind.COMPILE_ERROR) {
                    yield compilesMismatch(check, new Outcome(Kind.OUTPUT, actual.value()),
                            "Running this code prints: " + actual.value() + ".", actual);
                }
                if (correct.kind() == Kind.OUTPUT && correct.value().equals(actual.value())) {
                    yield match(actual.value());
                }
                int index = indexOf(check.wrong(), new Outcome(Kind.OUTPUT, actual.value()));
                yield index >= 0 ? printsMismatch(actual.value(), index) : Verdict.SKIPPED;
            }
        };
    }

    /**
     * The key names an exception and the code threw one. A key naming a superclass of the thrown exception
     * ({@code IndexOutOfBoundsException} for an array index) is right. When a name cannot be looked up, only a wrong
     * answer naming the thrown exception exactly is evidence.
     */
    private static Verdict compareExceptions(Actual actual, Check check) {
        String expected = check.correct().value();
        if (expected.equals(actual.value())) {
            return match(actual.value());
        }
        Optional<Class<?>> expectedClass = exceptionClass(expected);
        Optional<Class<?>> thrownClass = exceptionClass(actual.value());
        if (expectedClass.isPresent() && thrownClass.isPresent()) {
            return expectedClass.get().isAssignableFrom(thrownClass.get())
                    ? match(actual.value()) : throwsMismatch(actual, check);
        }
        return namesActualException(actual, check) ? throwsMismatch(actual, check) : Verdict.SKIPPED;
    }

    /**
     * "It compiles" is evidence only when the snippet ran as written: a wrapped snippet or a key about imports or
     * unknown names may be right about the snippet as the question shows it.
     */
    private static Verdict compilesMismatch(Check check, Outcome actualOutcome, String explanation, Actual actual) {
        if (!compileClaimRefutable(check)) {
            return Verdict.SKIPPED;
        }
        return new Verdict(Status.MISMATCH, actual.value(), "the correct answer is wrong: this code compiles and runs",
                indexOf(check.wrong(), actualOutcome), explanation);
    }

    private static boolean compileClaimRefutable(Check check) {
        return !check.program().wrapped() && !IMPORT_WORDING.matcher(check.question().correctAnswer()).find();
    }

    /**
     * True when the snippet prints exactly one thing and the question mentions it (such as {@code total} in "What is
     * total after the loop?"); otherwise the printed value may not be the one the question asks for.
     */
    private static boolean printsWhatTheQuestionAsks(LlmMultipleChoice q) {
        String code = Objects.requireNonNullElse(q.code(), "");
        Matcher print = PRINT_CALL.matcher(code);
        if (!print.find()) {
            return false;
        }
        String argument = argumentAt(code, print.end());
        if (print.find() || argument == null || argument.isBlank()) {
            return false;
        }
        return Objects.requireNonNullElse(q.question(), "").contains(argument.strip());
    }

    /** The text up to the parenthesis that closes the one opened just before {@code start}, or null. */
    private static String argumentAt(String code, int start) {
        int depth = 1;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return code.substring(start, i);
            }
        }
        return null;
    }

    private static boolean namesActualException(Actual actual, Check check) {
        return indexOf(check.wrong(), new Outcome(Kind.EXCEPTION, actual.value())) >= 0;
    }

    /** The exception class of a simple name in the usual JDK packages, if there is one. */
    private static Optional<Class<?>> exceptionClass(String simpleName) {
        for (String pkg : EXCEPTION_PACKAGES) {
            try {
                Class<?> type = Class.forName(pkg + "." + simpleName, false, SnippetVerifier.class.getClassLoader());
                if (Throwable.class.isAssignableFrom(type)) {
                    return Optional.of(type);
                }
            } catch (ClassNotFoundException | LinkageError e) {
                // Not in this package.
            }
        }
        return Optional.empty();
    }

    /** What the two runs did, or null when it is not reliable (they differ, time out, or print identity hashes). */
    private static Actual actual(CodeRunner.Execution execution) {
        if (!execution.compiled()) {
            String first = execution.compileError().lines().findFirst().orElse("").strip();
            return new Actual(Kind.COMPILE_ERROR, LINE_PREFIX.matcher(first).replaceFirst(""), null);
        }
        if (execution.runs().size() != 2) {
            return null;
        }
        CodeRunner.RunResult first = execution.runs().get(0);
        CodeRunner.RunResult second = execution.runs().get(1);
        String output = CodeRunner.normalizeOutput(first.output());
        if (first.status() != second.status() || !output.equals(CodeRunner.normalizeOutput(second.output()))
                || !Objects.equals(first.error(), second.error())
                || first.status() == CodeRunner.Status.TIMEOUT || first.status() == CodeRunner.Status.OUTPUT_LIMIT
                || IDENTITY_HASH.matcher(output).find()) {
            return null;
        }
        if (first.status() == CodeRunner.Status.RUNTIME_ERROR) {
            // Anything else on standard error (such as "Main method not found") comes from our wrapping.
            Matcher uncaught = UNCAUGHT.matcher(Objects.requireNonNullElse(first.error(), ""));
            return uncaught.find() ? new Actual(Kind.EXCEPTION, simpleName(uncaught.group(1)), null) : null;
        }
        String lastLine = output.lines().filter(line -> !line.isBlank()).reduce((a, b) -> b)
                .map(SnippetProgram::normalize).orElse(null);
        return new Actual(Kind.OUTPUT, SnippetProgram.normalize(output), lastLine);
    }

    /** The first wrong answer that claims {@code outcome}, or -1. */
    private static int indexOf(List<LlmWrongAnswer> wrong, Outcome outcome) {
        for (int i = 0; i < wrong.size(); i++) {
            LlmWrongAnswer answer = wrong.get(i);
            if (answer != null && SnippetProgram.expected(answer.answer()).equals(outcome)) {
                return i;
            }
        }
        return -1;
    }

    private static Verdict match(String actual) {
        return new Verdict(Status.MATCH, actual, null, -1, null);
    }

    private static Verdict printsMismatch(String output, int index) {
        return new Verdict(Status.MISMATCH, output, "the correct answer is wrong: running this code prints \""
                + cut(output, MAX_OUTPUT_IN_PROBLEM) + "\"", index, "Running this code prints: " + output + ".");
    }

    private static Verdict throwsMismatch(Actual actual, Check check) {
        return new Verdict(Status.MISMATCH, actual.value(), "the correct answer is wrong: this code throws "
                + cut(actual.value(), MAX_MESSAGE_IN_PROBLEM),
                indexOf(check.wrong(), new Outcome(Kind.EXCEPTION, actual.value())),
                "Running this code throws " + actual.value() + ".");
    }

    private static Verdict skipped(LlmMultipleChoice q, String reason) {
        log.debug("Snippet check skipped for \"{}\": {}", shorten(q.question()), reason);
        return Verdict.SKIPPED;
    }

    private static String simpleName(String className) {
        String name = className.substring(className.lastIndexOf('.') + 1);
        return name.substring(name.lastIndexOf('$') + 1);
    }

    private static String cut(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars - 3) + "...";
    }

    private static String shorten(String text) {
        String oneLine = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 77) + "...";
    }
}
