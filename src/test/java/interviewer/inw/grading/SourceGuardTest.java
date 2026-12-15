package interviewer.inw.grading;

import interviewer.inw.grading.CodeRunner.RunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SourceGuardTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            new ProcessBuilder("ls").start();                        | ProcessBuilder, for starting processes
            Runtime.getRuntime().exec("ls");                         | Runtime.getRuntime, for starting processes
            ProcessHandle.current().pid();                           | ProcessHandle, for starting processes
            rt.exec ("ls");                                          | exec(, for starting processes
            System.exit(0);                                          | System.exit, for stopping the JVM
            rt.halt(1);                                              | halt(, for stopping the JVM
            var s = new java.net.ServerSocket(80);                   | java.net, for network access
            Socket s = null;                                         | Socket, for network access
            URL u = null;                                            | URL, for network access
            HttpClient c = null;                                     | HttpClient, for network access
            java.nio.file.Files.readString(p);                       | java.nio.file, for file access
            Files.readAllLines(p);                                   | Files, for file access
            Paths.get("/etc/passwd");                                | Paths, for file access
            var p = Path.of("/etc/passwd");                          | Path.of, for file access
            new File("x").delete();                                  | File, for file access
            new FileInputStream("x");                                | FileInputStream, for file access
            new FileWriter("x");                                     | FileWriter, for file access
            new RandomAccessFile("x", "rw");                         | RandomAccessFile, for file access
            java.lang.reflect.Method m = null;                       | java.lang.reflect, for reflection or code loading
            Class.forName("java.lang.Runtime");                      | Class.forName, for reflection or code loading
            Solution.class.getDeclaredMethods();                     | getDeclaredMethod, for reflection or code loading
            f.setAccessible(true);                                   | setAccessible, for reflection or code loading
            MethodHandles.lookup();                                  | MethodHandles, for reflection or code loading
            ClassLoader.getSystemClassLoader();                      | ClassLoader, for reflection or code loading
            sun.misc.Signal s = null;                                | sun., for reflection or code loading
            javax.script.ScriptEngine e = null;                      | javax.script, for reflection or code loading
            ToolProvider.getSystemJavaCompiler();                    | ToolProvider, for reflection or code loading
            System.getenv("LLM_API_KEY");                            | System.getenv, for changing the JVM's state
            System.setProperty("a", "b");                            | System.setProperty, for changing the JVM's state
            System.loadLibrary("evil");                              | System.loadLibrary, for changing the JVM's state
            System.setOut(null);                                     | System.setOut, for changing the JVM's state
            Thread.setDefaultUncaughtExceptionHandler(null);         | Thread.setDefaultUncaughtExceptionHandler, for changing the JVM's state
            Runtime.getRuntime().addShutdownHook(t);                 | Runtime.getRuntime, for starting processes
            r.addShutdownHook(t);                                    | addShutdownHook, for changing the JVM's state
            """)
    void blocksEveryGroup(String statement, String reason) {
        assertThat(SourceGuard.violation(inSolution(statement))).contains(reason);
    }

    @Test
    void importsAreBlockedToo() {
        assertThat(SourceGuard.violation("import java.net.*;\n" + inSolution("int x = 1;")))
                .contains("java.net, for network access");
        assertThat(SourceGuard.violation("import static java.lang.System.exit;\n" + inSolution("exit(0);")))
                .contains("System.exit, for stopping the JVM");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            IntConsumer e = System::exit;                                | System.exit, for stopping the JVM
            Supplier<Runtime> r = Runtime::getRuntime;                   | Runtime.getRuntime, for starting processes
            Function<String, String> env = System :: getenv;             | System.getenv, for changing the JVM's state
            """)
    void methodReferencesAreBlockedLikeCalls(String statement, String reason) {
        assertThat(SourceGuard.violation(inSolution(statement))).contains(reason);
    }

    @Test
    void harmlessMethodReferencesAreAllowed() {
        assertThat(SourceGuard.violation(inSolution(
                "List<String> s = map.entrySet().stream().map(Map.Entry::getKey).map(String::valueOf).toList();")))
                .isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            Runtime.class.getMethod("getRuntime").invoke(null);
            System.class.getMethod("exit", int.class).invoke(null, 0);
            "".getClass().forName("java.lang.Runtime");
            Object o = Solution.class.getConstructors()[0].newInstance();
            """)
    void reflectionWithoutImportsIsBlocked(String statement) {
        assertThat(SourceGuard.violation(inSolution(statement)))
                .hasValueSatisfying(reason -> assertThat(reason).endsWith(", for reflection or code loading"));
    }

    @Test
    void aWildcardStaticImportOfSystemIsBlocked() {
        assertThat(SourceGuard.violation("import static java.lang.System.*;\n" + inSolution("exit(0);")))
                .contains("static import of System.* or Runtime.*, for changing the JVM's state");
        assertThat(SourceGuard.violation("import static java.lang.Runtime .*;\n" + inSolution("int x = 1;")))
                .isPresent();
        assertThat(SourceGuard.violation("import static java.lang.Math.*;\n" + inSolution("int x = max(1, 2);")))
                .isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            new PrintWriter("f").println(1);
            new PrintStream("f");
            new java.util.Formatter("f");
            new PrintWriter( name );
            """)
    void writersOpenedByFileNameAreBlocked(String statement) {
        assertThat(SourceGuard.violation(inSolution(statement)))
                .hasValueSatisfying(reason -> assertThat(reason).endsWith(", for file access"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            PrintWriter out = new PrintWriter(System.out);
            PrintWriter out = new PrintWriter( System.out, true );
            PrintStream err = new PrintStream(System.err);
            PrintWriter out = new PrintWriter(new BufferedWriter(new OutputStreamWriter(System.out)));
            Formatter f = new Formatter();
            Formatter f = new Formatter( );
            """)
    void writersOnStandardOutputAreAllowed(String statement) {
        assertThat(SourceGuard.violation(inSolution(statement))).isEmpty();
    }

    @Test
    void unicodeEscapesCannotHideAName() {
        // The source text is: \u0052untime.getRuntime().exec("calc");
        assertThat(SourceGuard.violation(inSolution("\\u0052untime.getRuntime().exec(\"calc\");")))
                .contains("Runtime.getRuntime, for starting processes");
        // Several u's are allowed by javac as well.
        assertThat(SourceGuard.violation(inSolution("System.\\uuuu0065xit(0);")))
                .contains("System.exit, for stopping the JVM");
    }

    @Test
    void anEscapedBackslashDoesNotStartAUnicodeEscape() {
        // In source, \\u0041 is a backslash followed by "u0041", not an escape.
        assertThat(SourceGuard.translateUnicodeEscapes("a\\\\u0041")).isEqualTo("a\\\\u0041");
        assertThat(SourceGuard.translateUnicodeEscapes("a\\u0041")).isEqualTo("aA");
    }

    @Test
    void spacesAndCommentsAroundTheDotDoNotHideAName() {
        assertThat(SourceGuard.violation(inSolution("System /* x */ . \n exit(0);")))
                .contains("System.exit, for stopping the JVM");
    }

    @Test
    void namesInCommentsAndLiteralsAreAllowed() {
        String code = """
                class Solution {
                    // Reads the File like Runtime.getRuntime() would, see java.net
                    /* System.exit(0) is never called. ProcessBuilder */
                    /** Uses no File. */
                    public String describe() {
                        char quote = '"';
                        char escaped = '\\'';
                        String text = "File \\" System.exit(0) \\" java.net";
                        String block = \"""
                                Socket "File" \\\""" ProcessBuilder
                                \""";
                        return text + quote + escaped + block;
                    }
                }
                """;

        assertThat(SourceGuard.violation(code)).isEmpty();
    }

    @Test
    void aNormalSolutionIsAllowed() {
        String code = """
                import java.io.BufferedReader;
                import java.io.InputStreamReader;
                import java.io.PrintWriter;
                import java.util.*;
                import java.util.stream.*;

                class Solution {
                    record Pair(int left, int right) { }

                    private final Map<Integer, Integer> memo = new HashMap<>();

                    public int climb(int n) {
                        if (n <= 2) {
                            return n;
                        }
                        return memo.computeIfAbsent(n, k -> climb(k - 1) + climb(k - 2));
                    }

                    public String join(int[] values) {
                        StringBuilder text = new StringBuilder();
                        for (int value : values) {
                            text.append(Math.max(value, 0)).append(',');
                        }
                        return Arrays.stream(values).boxed().map(String::valueOf).collect(Collectors.joining(" "))
                                + text;
                    }

                    public void run() throws Exception {
                        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
                        PrintWriter out = new PrintWriter(System.out);
                        Thread worker = new Thread(() -> out.println(in.lines().count()));
                        worker.start();
                        worker.join();
                        out.flush();
                    }
                }
                """;

        assertThat(SourceGuard.violation(code)).isEmpty();
        assertThat(SourceGuard.violation(null)).isEmpty();
        assertThat(SourceGuard.violation(" ")).isEmpty();
    }

    @Test
    void namesThatOnlyContainABlockedWordAreAllowed() {
        assertThat(SourceGuard.violation(inSolution("int fileCount = 0; String profile = \"\"; int urls = 1;")))
                .isEmpty();
        assertThat(SourceGuard.violation(inSolution("FileList list = null;"))).isEmpty();
    }

    /**
     * The server's Judge helper uses java.lang.reflect.Array, so callers screen only the untrusted parts; the
     * assembled program must still run.
     */
    @Test
    void theJudgeHelperIsNotScreenedAndStillRuns() {
        String solution = """
                class Solution {
                    public int[] twice(int[] values) {
                        return Arrays.stream(values).map(v -> v * 2).toArray();
                    }
                }
                """;
        String harness = """
                public class Main {
                    public static void main(String[] args) {
                        Judge.print(new Solution().twice(Judge.readIntArray()));
                    }
                }
                """;
        String program = JudgeProgram.assemble(solution, harness);

        assertThat(SourceGuard.violation(solution)).isEmpty();
        assertThat(SourceGuard.violation(harness)).isEmpty();
        assertThat(SourceGuard.violation(program)).contains("java.lang.reflect, for reflection or code loading");

        RunResult run = new CodeRunner(Duration.ofSeconds(5), 4096).execute(program, List.of("[1,2,3]")).runs().get(0);
        assertThat(run.passed("[2,4,6]")).isTrue();
    }

    private static String inSolution(String statement) {
        return """
                class Solution {
                    public void solve() throws Exception {
                        %s
                    }
                }
                """.formatted(statement);
    }
}
