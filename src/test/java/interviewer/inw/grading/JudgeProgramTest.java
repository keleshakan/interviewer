package interviewer.inw.grading;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JudgeProgramTest {

    private static final String HARNESS = """
            public class Main {
                public static void main(String[] args) {
                    int[] nums = Judge.readIntArray();
                    int target = Judge.readInt();
                    Judge.print(new Solution().pairWithSum(nums, target));
                }
            }
            """;

    private static final String SOLUTION = """
            import java.util.HashMap;
            import java.util.Map;

            public class Solution {
                public int[] pairWithSum(int[] nums, int target) {
                    Map<Integer, Integer> seen = new HashMap<>();
                    for (int i = 0; i < nums.length; i++) {
                        Integer j = seen.get(target - nums[i]);
                        if (j != null) {
                            return new int[] {j, i};
                        }
                        seen.put(nums[i], i);
                    }
                    return new int[0];
                }
            }
            """;

    private final CodeRunner runner = new CodeRunner(Duration.ofSeconds(5), 4096);

    @Test
    void aSolutionWithItsHarnessRunsOnLeetCodeStyleInput() {
        CodeRunner.Execution execution = runner.execute(JudgeProgram.assemble(SOLUTION, HARNESS),
                List.of("[2,7,11,15]\n9", "[3,3]\n6", "[1,2]\n7"));

        assertThat(execution.compileError()).isNull();
        assertThat(execution.runs()).extracting(CodeRunner.RunResult::output)
                .map(CodeRunner::normalizeOutput)
                .containsExactly("[0,1]", "[0,1]", "[]");
    }

    @Test
    void theJudgeReadsAndPrintsEveryKindOfValue() {
        String harness = """
                import java.util.List;

                public class Main {
                    public static void main(String[] args) {
                        String word = Judge.readString();
                        String[] words = Judge.readStringArray();
                        int[][] grid = Judge.readIntMatrix();
                        char[][] cells = Judge.readCharMatrix();
                        List<Integer> list = Judge.readIntList();
                        long big = Judge.readLong();
                        boolean flag = Judge.readBoolean();
                        Judge.print(word);
                        Judge.print(words);
                        Judge.print(grid);
                        Judge.print(cells[1][0]);
                        Judge.print(List.of(list, List.of()));
                        Judge.print(big + 1);
                        Judge.print(!flag);
                        Judge.print(2.5);
                        Judge.print(null);
                    }
                }
                """;
        CodeRunner.Execution execution = runner.execute(JudgeProgram.assemble("class Solution {}", harness),
                List.of(String.join("\n", "\"hello, world\"", "[\"a\",\"b,c\"]", "[[1,2],[],[3]]",
                        "[[\"1\",\"0\"],[\"0\",\"1\"]]", "[4, 5]", "9000000000", "true")));

        assertThat(execution.compileError()).isNull();
        assertThat(CodeRunner.normalizeOutput(execution.runs().getFirst().output())).isEqualTo(String.join("\n",
                "\"hello, world\"", "[\"a\",\"b,c\"]", "[[1,2],[],[3]]", "\"0\"", "[[4,5],[]]", "9000000001",
                "false", "2.50000", "null"));
    }

    @Test
    void importsAreMergedAndAPublicSolutionStillCompiles() {
        String source = JudgeProgram.assemble(SOLUTION, HARNESS);

        assertThat(source).startsWith("import java.util.*;\nimport java.util.HashMap;\nimport java.util.Map;\n");
        assertThat(source).contains("\nclass Solution {").doesNotContain("public class Solution");
        assertThat(source.indexOf("public class Main")).isLessThan(source.indexOf("class Solution"));
    }
}
