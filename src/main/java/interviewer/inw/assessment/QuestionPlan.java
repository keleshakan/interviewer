package interviewer.inw.assessment;

import interviewer.inw.assessment.QuestionKinds.Kind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Decides what each question is about before the model writes it: a different topic for every multiple-choice
 * question, a different kind for every story, code and concept question (see {@link QuestionKinds}; at most one code
 * question asks what is wrong), a level-appropriate theme for every code snippet, a different setting, role and
 * opening line for every story, and a different algorithm pattern for each LeetCode-style coding question.
 * Chosen here at random, because a small model left to itself writes near-identical questions
 * ("You are a backend developer at ...").
 */
record QuestionPlan(
        List<StoryQuestion> storyQuestions,
        List<CodeQuestion> codeQuestions,
        List<ConceptQuestion> conceptQuestions,
        List<CodingPlan> codingQuestions
) {

    private static final List<String> SETTINGS = List.of(
            "an online grocery delivery service", "a hospital appointment system", "a mobile banking app",
            "a multiplayer game backend", "an airline booking platform", "a ride-hailing app",
            "a warehouse management system", "a video streaming service", "an online learning platform for schools",
            "a smart energy meter platform", "a hotel booking site", "an insurance claims system",
            "a social media news feed", "a stock trading platform", "a public transport ticketing system",
            "a telecom billing system", "a recruitment platform", "a car rental service", "a music streaming app",
            "a tax filing portal", "a fitness tracking app", "a real-estate listings site", "a payment gateway",
            "a parcel tracking service");

    private static final List<String> ROLES = List.of(
            "a backend developer", "the on-call engineer", "a new joiner in your second week", "the tech lead",
            "a developer reviewing a colleague's pull request", "a consultant brought in to help",
            "a developer on the platform team", "a full-stack developer", "the developer who owns the service",
            "a developer mentoring a junior colleague");

    /** One story per story question. */
    static final int STORIES = AssessmentSchema.STORY_QUESTIONS;

    /** {@code company} is an invented name (see {@link RealNames}), so the model does not reach for a real one. */
    record Story(String setting, String company, String role, String opening) {

        String describe() {
            return "Setting: " + setting + " called " + company + ". Your role: " + role + ". " + opening;
        }
    }

    record StoryQuestion(String topic, Kind kind, Story story) {
    }

    /** {@code theme} is the level-appropriate pitfall the snippet is built around (see {@link CodeThemes}). */
    record CodeQuestion(String topic, Kind kind, String theme) {
    }

    record ConceptQuestion(String topic, Kind kind) {
    }

    /** A coding question: a LeetCode-style problem of {@code difficulty} built on {@code pattern}. */
    record CodingPlan(String difficulty, String pattern) {
    }

    static QuestionPlan random(Seniority seniority, Random random) {
        List<String> settings = shuffled(SETTINGS, random);
        List<String> roles = shuffled(ROLES, random);
        List<String> companies = shuffled(RealNames.INVENTED, random);
        // Every story gets a different kind, and an opening that suits its kind and no other story has.
        List<Kind> storyKinds = shuffled(QuestionKinds.STORY, random).subList(0, STORIES);
        List<String> openings = new ArrayList<>();
        for (Kind kind : storyKinds) {
            openings.add(Stream.concat(shuffled(kind.openings(), random).stream(),
                            shuffled(QuestionKinds.OPENINGS, random).stream())
                    .filter(opening -> !openings.contains(opening))
                    .findFirst()
                    .orElseThrow());
        }
        List<Story> stories = IntStream.range(0, STORIES)
                .mapToObj(i -> new Story(settings.get(i), companies.get(i), roles.get(i), openings.get(i)))
                .toList();

        // Code questions go first: each takes a theme for this level with a topic no other code question has, and a
        // different kind; at most one of them asks what is wrong (a bug or a fix).
        List<Kind> codeKinds = new ArrayList<>();
        for (Kind kind : shuffled(QuestionKinds.CODE, random)) {
            boolean secondWhatIsWrong = kind.asksWhatIsWrong() && codeKinds.stream().anyMatch(Kind::asksWhatIsWrong);
            if (codeKinds.size() < AssessmentSchema.CODE_QUESTIONS && !secondWhatIsWrong) {
                codeKinds.add(kind);
            }
        }
        List<CodeQuestion> codeQuestions = new ArrayList<>();
        Set<String> usedTopics = new HashSet<>();
        for (CodeThemes.CodeTheme theme : shuffled(CodeThemes.forLevel(seniority), random)) {
            if (codeQuestions.size() < AssessmentSchema.CODE_QUESTIONS && usedTopics.add(theme.topic())) {
                codeQuestions.add(new CodeQuestion(theme.topic(), codeKinds.get(codeQuestions.size()),
                        theme.description()));
            }
        }

        // The other questions share the remaining topics.
        List<String> topics = new ArrayList<>(shuffled(AssessmentSchema.TOPICS, random));
        topics.removeAll(usedTopics);
        int storyCount = AssessmentSchema.STORY_QUESTIONS;
        List<StoryQuestion> storyQuestions = IntStream.range(0, storyCount)
                .mapToObj(i -> new StoryQuestion(topics.get(i), storyKinds.get(i), stories.get(i)))
                .toList();
        List<Kind> conceptKinds = shuffled(QuestionKinds.CONCEPT, random);
        List<ConceptQuestion> conceptQuestions = IntStream.range(0, AssessmentSchema.CONCEPT_QUESTIONS)
                .mapToObj(i -> new ConceptQuestion(topics.get(storyCount + i), conceptKinds.get(i % conceptKinds.size())))
                .toList();
        // Every coding question gets a different pattern, so the two problems need different techniques.
        String difficulty = CodingPatterns.difficulty(seniority);
        List<CodingPlan> codingQuestions = shuffled(CodingPatterns.forLevel(seniority), random).stream()
                .limit(AssessmentSchema.CODING_QUESTIONS)
                .map(pattern -> new CodingPlan(difficulty, pattern))
                .toList();
        return new QuestionPlan(storyQuestions, List.copyOf(codeQuestions), conceptQuestions, codingQuestions);
    }

    /** The whole plan as prompt text (for the log). */
    String describe() {
        return describeMultipleChoice() + describeCoding();
    }

    /** The multiple-choice part of the plan as prompt text. */
    String describeMultipleChoice() {
        return describeMultipleChoice(indexes(storyQuestions), indexes(codeQuestions), indexes(conceptQuestions));
    }

    /**
     * Only the given multiple-choice questions (0-based indexes within each group), numbered from 1 within each
     * group; a group without questions is left out. Used to rewrite single questions.
     */
    String describeMultipleChoice(List<Integer> stories, List<Integer> code, List<Integer> concepts) {
        StringBuilder text = new StringBuilder();
        if (!stories.isEmpty()) {
            text.append("storyQuestions, in this order:\n");
            for (int n = 0; n < stories.size(); n++) {
                StoryQuestion q = storyQuestions.get(stories.get(n));
                text.append(n + 1).append(". Topic: ").append(q.topic()).append(". ").append(describe(q.kind()))
                        .append(' ').append(q.story().describe()).append('\n');
            }
        }
        if (!code.isEmpty()) {
            text.append("codeQuestions, in this order:\n");
            for (int n = 0; n < code.size(); n++) {
                CodeQuestion q = codeQuestions.get(code.get(n));
                text.append(n + 1).append(". Topic: ").append(q.topic()).append(". ").append(describe(q.kind()))
                        .append(" The snippet is built around: ").append(q.theme()).append(".\n");
            }
        }
        if (!concepts.isEmpty()) {
            text.append("conceptQuestions, in this order:\n");
            for (int n = 0; n < concepts.size(); n++) {
                ConceptQuestion q = conceptQuestions.get(concepts.get(n));
                text.append(n + 1).append(". Topic: ").append(q.topic()).append(". ").append(describe(q.kind()))
                        .append('\n');
            }
        }
        return text.toString();
    }

    /** The coding part of the plan as prompt text. */
    String describeCoding() {
        StringBuilder text = new StringBuilder("codingQuestions, in this order:\n");
        for (int i = 0; i < codingQuestions.size(); i++) {
            CodingPlan q = codingQuestions.get(i);
            text.append(i + 1).append(". An original ").append(q.difficulty())
                    .append(" LeetCode-style problem whose solution uses ").append(q.pattern()).append(".\n");
        }
        return text.toString();
    }

    /** "Kind: name: instruction." */
    static String describe(Kind kind) {
        return "Kind: " + kind.name() + ": " + kind.instruction() + ".";
    }

    private static List<Integer> indexes(List<?> list) {
        return IntStream.range(0, list.size()).boxed().toList();
    }

    private static <T> List<T> shuffled(List<T> values, Random random) {
        List<T> copy = new ArrayList<>(values);
        Collections.shuffle(copy, random);
        return copy;
    }
}
