package interviewer.inw.assessment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Decides what each question is about before the model writes it: a different topic for every multiple-choice
 * question, a different kind for every code and concept question, a level-appropriate theme for every code snippet,
 * a different setting, role and opening line for every story, and the kind and subject of the classic question.
 * Chosen here at random, because a small model left to itself writes near-identical questions
 * ("You are a backend developer at ...").
 */
record QuestionPlan(
        List<StoryQuestion> storyQuestions,
        List<CodeQuestion> codeQuestions,
        List<ConceptQuestion> conceptQuestions,
        Story codingStory,
        ClassicPlan classicQuestion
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

    private static final List<String> OPENINGS = List.of(
            "Begin with the alert that went off, including the time.",
            "Begin with a quoted chat message from a named colleague.",
            "Begin with a customer's complaint, quoted.",
            "Begin with a review comment on a pull request, quoted.",
            "Begin in the middle of a planning meeting.",
            "Begin with a number on a monitoring dashboard.",
            "Begin with a line from a log file.",
            "Begin with the deadline the team is facing.",
            "Begin with the title of a bug report, quoted.",
            "Begin with what your manager asked you that morning.");

    /** The story questions, then the coding and the classic question (used only for a scenario question). */
    static final int STORIES = AssessmentSchema.STORY_QUESTIONS + 2;

    record Story(String setting, String role, String opening) {

        String describe() {
            return "Setting: " + setting + ". Your role: " + role + ". " + opening;
        }
    }

    record StoryQuestion(String topic, Story story) {
    }

    /** {@code theme} is the level-appropriate pitfall the snippet is built around (see {@link CodeThemes}). */
    record CodeQuestion(String topic, String kind, String theme) {
    }

    record ConceptQuestion(String topic, String kind) {
    }

    /** {@code subject} is null for a scenario question, whose story sets the subject; {@code story} is null otherwise. */
    record ClassicPlan(ClassicKind kind, String subject, Story story) {
    }

    static QuestionPlan random(Seniority seniority, Random random) {
        List<String> settings = shuffled(SETTINGS, random);
        List<String> roles = shuffled(ROLES, random);
        List<String> openings = shuffled(OPENINGS, random);
        List<Story> stories = IntStream.range(0, STORIES)
                .mapToObj(i -> new Story(settings.get(i), roles.get(i), openings.get(i)))
                .toList();

        // Code questions go first: each takes a theme for this level with a topic no other code question has.
        List<String> codeKinds = shuffled(AssessmentSchema.CODE_KINDS, random);
        List<CodeQuestion> codeQuestions = new ArrayList<>();
        Set<String> usedTopics = new HashSet<>();
        for (CodeThemes.CodeTheme theme : shuffled(CodeThemes.forLevel(seniority), random)) {
            if (codeQuestions.size() < AssessmentSchema.CODE_QUESTIONS && usedTopics.add(theme.topic())) {
                codeQuestions.add(new CodeQuestion(theme.topic(),
                        codeKinds.get(codeQuestions.size() % codeKinds.size()), theme.description()));
            }
        }

        // The other questions share the remaining topics.
        List<String> topics = new ArrayList<>(shuffled(AssessmentSchema.TOPICS, random));
        topics.removeAll(usedTopics);
        int storyCount = AssessmentSchema.STORY_QUESTIONS;
        List<StoryQuestion> storyQuestions = IntStream.range(0, storyCount)
                .mapToObj(i -> new StoryQuestion(topics.get(i), stories.get(i)))
                .toList();
        List<String> conceptKinds = shuffled(AssessmentSchema.CONCEPT_KINDS, random);
        List<ConceptQuestion> conceptQuestions = IntStream.range(0, AssessmentSchema.CONCEPT_QUESTIONS)
                .mapToObj(i -> new ConceptQuestion(topics.get(storyCount + i), conceptKinds.get(i % conceptKinds.size())))
                .toList();
        return new QuestionPlan(storyQuestions, List.copyOf(codeQuestions), conceptQuestions,
                stories.get(storyCount), classicPlan(stories.get(storyCount + 1), random));
    }

    private static ClassicPlan classicPlan(Story story, Random random) {
        ClassicKind[] kinds = ClassicKind.values();
        ClassicKind kind = kinds[random.nextInt(kinds.length)];
        if (kind.hasStory()) {
            return new ClassicPlan(kind, null, story);
        }
        List<String> subjects = kind.subjects();
        return new ClassicPlan(kind, subjects.get(random.nextInt(subjects.size())), null);
    }

    /** The plan as prompt text. */
    String describe() {
        StringBuilder text = new StringBuilder("storyQuestions, in this order:\n");
        for (int i = 0; i < storyQuestions.size(); i++) {
            StoryQuestion q = storyQuestions.get(i);
            text.append(i + 1).append(". Topic: ").append(q.topic()).append(". ").append(q.story().describe()).append('\n');
        }
        text.append("codeQuestions, in this order:\n");
        for (int i = 0; i < codeQuestions.size(); i++) {
            CodeQuestion q = codeQuestions.get(i);
            text.append(i + 1).append(". Topic: ").append(q.topic()).append(". Kind: ").append(q.kind())
                    .append(". The snippet is built around: ").append(q.theme()).append(".\n");
        }
        text.append("conceptQuestions, in this order:\n");
        for (int i = 0; i < conceptQuestions.size(); i++) {
            ConceptQuestion q = conceptQuestions.get(i);
            text.append(i + 1).append(". Topic: ").append(q.topic()).append(". Kind: ").append(q.kind()).append(".\n");
        }
        text.append("codingQuestion story: ").append(codingStory.describe()).append('\n');
        ClassicKind kind = classicQuestion.kind();
        text.append("classicQuestion: ").append(kind.label().toLowerCase(Locale.ROOT)).append(" question, ")
                .append(kind.instruction()).append(". ")
                .append(kind.hasStory() ? "Story: " + classicQuestion.story().describe()
                        : "Subject: " + classicQuestion.subject() + ".")
                .append('\n');
        return text.toString();
    }

    private static <T> List<T> shuffled(List<T> values, Random random) {
        List<T> copy = new ArrayList<>(values);
        Collections.shuffle(copy, random);
        return copy;
    }
}
