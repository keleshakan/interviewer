package interviewer.inw.grading;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Rejects untrusted Java source (candidate code, the model's reference solution and harness) that uses APIs a
 * test program never needs: processes, files, network, reflection and code loading, or changes to the JVM.
 * <p>
 * Defence in depth only: a determined attacker can still find gaps, which is why {@link CodeRunner} can also run
 * code in a container. Callers check the untrusted parts, not the assembled program, because the server's own
 * {@code Judge} helper uses {@code java.lang.reflect.Array}.
 */
public final class SourceGuard {

    private static final String PROCESSES = "starting processes";
    private static final String EXIT = "stopping the JVM";
    private static final String NETWORK = "network access";
    private static final String FILES = "file access";
    private static final String REFLECTION = "reflection or code loading";
    private static final String JVM_STATE = "changing the JVM's state";

    private static final List<Rule> RULES = List.of(
            rule("ProcessBuilder", "\\bProcessBuilder\\b", PROCESSES),
            rule("Runtime.getRuntime", "\\bRuntime\\.getRuntime\\b", PROCESSES),
            rule("ProcessHandle", "\\bProcessHandle\\b", PROCESSES),
            rule("exec(", "\\.exec\\s*\\(", PROCESSES),
            rule("System.exit", "\\bSystem\\.exit\\b", EXIT),
            rule("Runtime.halt", "\\bRuntime\\.halt\\b", EXIT),
            rule("halt(", "\\.halt\\s*\\(", EXIT),
            rule("java.net", "\\bjava\\.net\\b", NETWORK),
            rule("Socket", "\\bSocket\\b", NETWORK),
            rule("URL", "\\bURL\\b", NETWORK),
            rule("HttpClient", "\\bHttpClient\\b", NETWORK),
            rule("java.nio.file", "\\bjava\\.nio\\.file\\b", FILES),
            rule("java.nio.channels", "\\bjava\\.nio\\.channels\\b", FILES),
            rule("Files", "\\bFiles\\.", FILES),
            rule("Paths", "\\bPaths\\.", FILES),
            rule("Path.of", "\\bPath\\.of\\b", FILES),
            rule("File", "\\bFile\\b", FILES),
            rule("FileInputStream", "\\bFileInputStream\\b", FILES),
            rule("FileOutputStream", "\\bFileOutputStream\\b", FILES),
            rule("FileReader", "\\bFileReader\\b", FILES),
            rule("FileWriter", "\\bFileWriter\\b", FILES),
            rule("RandomAccessFile", "\\bRandomAccessFile\\b", FILES),
            rule("FileDescriptor", "\\bFileDescriptor\\b", FILES),
            // These open a file when given a name; writing to System.out, another writer or nothing is fine.
            // Possessive \s*+ so the look-ahead sees the first argument, not a space before it.
            rule("a file name passed to PrintWriter, PrintStream or Formatter",
                    "\\bnew\\s+(?:java\\.io\\.|java\\.util\\.)?(?:PrintWriter|PrintStream|Formatter)\\s*\\(\\s*+"
                            + "(?!System\\.(?:out|err)\\b|new\\b|\\))", FILES),
            rule("java.lang.reflect", "\\bjava\\.lang\\.reflect\\b", REFLECTION),
            rule("Class.forName", "\\bClass\\.forName\\b", REFLECTION),
            // The plural forms return the same objects, so they count too.
            rule("getDeclaredMethod", "\\bgetDeclaredMethods?\\b", REFLECTION),
            rule("getDeclaredField", "\\bgetDeclaredFields?\\b", REFLECTION),
            rule("getDeclaredConstructor", "\\bgetDeclaredConstructors?\\b", REFLECTION),
            rule("setAccessible", "\\bsetAccessible\\b", REFLECTION),
            rule("java.lang.invoke", "\\bjava\\.lang\\.invoke\\b", REFLECTION),
            rule("MethodHandles", "\\bMethodHandles\\b", REFLECTION),
            rule("ClassLoader", "\\bClassLoader\\b", REFLECTION),
            rule("defineClass", "\\bdefineClass\\b", REFLECTION),
            rule("Unsafe", "\\bUnsafe\\b", REFLECTION),
            rule("sun.", "\\bsun\\.", REFLECTION),
            rule("jdk.internal", "\\bjdk\\.internal\\b", REFLECTION),
            rule("javax.script", "\\bjavax\\.script\\b", REFLECTION),
            rule("ScriptEngine", "\\bScriptEngine\\b", REFLECTION),
            rule("javax.tools", "\\bjavax\\.tools\\b", REFLECTION),
            rule("ToolProvider", "\\bToolProvider\\b", REFLECTION),
            rule("java.lang.instrument", "\\bjava\\.lang\\.instrument\\b", REFLECTION),
            // Reflection needs no import: Runtime.class.getMethod("getRuntime").invoke(null).
            rule("forName", "\\bforName\\b", REFLECTION),
            rule("getMethod", "\\.getMethods?\\s*\\(", REFLECTION),
            rule("getConstructor", "\\.getConstructors?\\s*\\(", REFLECTION),
            rule("invoke(", "\\.invoke\\s*\\(", REFLECTION),
            rule("newInstance(", "\\.newInstance\\s*\\(", REFLECTION),
            // Would make exit(0) or getRuntime() callable without the class name.
            rule("static import of System.* or Runtime.*",
                    "\\bimport\\s+static\\s+java\\.lang\\.(?:System|Runtime)\\.\\*", JVM_STATE),
            rule("System.getenv", "\\bSystem\\.getenv\\b", JVM_STATE),
            rule("System.setProperty", "\\bSystem\\.setProperty\\b", JVM_STATE),
            rule("System.load", "\\bSystem\\.load\\b", JVM_STATE),
            rule("System.loadLibrary", "\\bSystem\\.loadLibrary\\b", JVM_STATE),
            rule("System.setIn", "\\bSystem\\.setIn\\b", JVM_STATE),
            rule("System.setOut", "\\bSystem\\.setOut\\b", JVM_STATE),
            rule("System.setErr", "\\bSystem\\.setErr\\b", JVM_STATE),
            rule("Thread.setDefaultUncaughtExceptionHandler", "\\bThread\\.setDefaultUncaughtExceptionHandler\\b",
                    JVM_STATE),
            rule("addShutdownHook", "\\baddShutdownHook\\b", JVM_STATE));

    /**
     * Java allows spaces and line breaks around the dot ({@code System . exit}), and a method reference
     * ({@code System::exit}) reaches the same method; both would hide a name.
     */
    private static final Pattern SPACED_DOT = Pattern.compile("\\s*(?:\\.|::)\\s*");

    private SourceGuard() {
    }

    /**
     * Empty when the source may run, otherwise a short reason the candidate can read, such as
     * {@code "java.net, for network access"}.
     */
    public static Optional<String> violation(String source) {
        if (source == null || source.isBlank()) {
            return Optional.empty();
        }
        String code = SPACED_DOT.matcher(withoutCommentsAndLiterals(translateUnicodeEscapes(source))).replaceAll(".");
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(code).find()) {
                return Optional.of(rule.name() + ", for " + rule.group());
            }
        }
        return Optional.empty();
    }

    /**
     * Translates Unicode escapes (backslash, one or more u, four hex digits) the way javac does before anything
     * else, so an escaped letter cannot hide {@code Runtime}. A backslash starts an escape only when an even number of
     * backslashes precede it.
     */
    static String translateUnicodeEscapes(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int backslashes = 0;
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\' && backslashes % 2 == 0 && i + 1 < source.length() && source.charAt(i + 1) == 'u') {
                int j = i + 1;
                while (j < source.length() && source.charAt(j) == 'u') {
                    j++;
                }
                if (j + 4 <= source.length() && isHex(source, j, j + 4)) {
                    out.append((char) Integer.parseInt(source, j, j + 4, 16));
                    i = j + 4;
                    // A translated backslash never starts another escape.
                    backslashes = 0;
                    continue;
                }
            }
            backslashes = c == '\\' ? backslashes + 1 : 0;
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * Replaces comments and char literals with a space and strings and text blocks with {@code ""}, so a comment or
     * message that mentions {@code File} is fine. Strings stay visible as {@code ""}: a string argument can be a file
     * name ({@code new PrintWriter("out.txt")}).
     */
    static String withoutCommentsAndLiterals(String code) {
        StringBuilder out = new StringBuilder(code.length());
        int i = 0;
        int n = code.length();
        while (i < n) {
            char c = code.charAt(i);
            if (c == '/' && i + 1 < n && code.charAt(i + 1) == '/') {
                i = indexOrEnd(code, "\n", i + 2);
                out.append(' ');
            } else if (c == '/' && i + 1 < n && code.charAt(i + 1) == '*') {
                int end = code.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
            } else if (code.startsWith("\"\"\"", i)) {
                i = endOfLiteral(code, i + 3, "\"\"\"", false);
                out.append("\"\"");
            } else if (c == '"') {
                i = endOfLiteral(code, i + 1, "\"", true);
                out.append("\"\"");
            } else if (c == '\'') {
                i = endOfLiteral(code, i + 1, "'", true);
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** The index after the closing delimiter, skipping escaped characters; a line break ends a broken literal. */
    private static int endOfLiteral(String code, int from, String close, boolean singleLine) {
        int i = from;
        while (i < code.length()) {
            char c = code.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (code.startsWith(close, i)) {
                return i + close.length();
            } else if (singleLine && c == '\n') {
                return i;
            } else {
                i++;
            }
        }
        return code.length();
    }

    private static int indexOrEnd(String text, String needle, int from) {
        int index = text.indexOf(needle, from);
        return index < 0 ? text.length() : index;
    }

    private static boolean isHex(String text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (Character.digit(text.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    private static Rule rule(String name, String regex, String group) {
        return new Rule(name, Pattern.compile(regex), group);
    }

    private record Rule(String name, Pattern pattern, String group) {
    }
}
