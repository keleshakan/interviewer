package interviewer.inw.assessment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * Builds the assessment of a queued job: whole groups from the question bank where it can supply them, the rest
 * written live. With nothing from the bank this is exactly {@link AssessmentGenerator#generate}. The live groups get a
 * plan that avoids the topics of the stored ones, so the ten topics stay different, and only they are checked,
 * reviewed and rewritten (the stored questions were checked when they entered the bank).
 */
final class AssessmentBuilder {

    private static final Logger log = LoggerFactory.getLogger(AssessmentBuilder.class);

    /**
     * @param refs the stored questions in the assessment, for recording that the user was served them
     * @param source GENERATED when nothing came from the bank, otherwise MIXED
     */
    record Built(GeneratedAssessment assessment, List<QuestionRef> refs, GenerationJob.Source source) {
    }

    private final AssessmentGenerator generator;
    private final QuestionSource questionSource;
    private final boolean useBank;

    AssessmentBuilder(AssessmentGenerator generator, QuestionSource questionSource, boolean useBank) {
        this.generator = generator;
        this.questionSource = questionSource;
        this.useBank = useBank;
    }

    /**
     * @param sourceKnown told MIXED before the live groups are written, so the status shows it while waiting
     * @throws GenerationCancelledException when {@code progress} says the job was cancelled
     */
    Built build(Seniority level, String username, GenerationProgress progress, Consumer<GenerationJob.Source> sourceKnown) {
        Optional<BankGroups> picked = pickGroups(level, username);
        if (picked.isEmpty()) {
            return new Built(generator.generate(level, progress), List.of(), GenerationJob.Source.GENERATED);
        }
        BankGroups bank = picked.get();
        Set<AssessmentPart> live = EnumSet.complementOf(EnumSet.copyOf(bank.parts()));
        QuestionPlan plan;
        try {
            plan = QuestionPlan.random(level, ThreadLocalRandom.current(), bank.topics(), live);
        } catch (IllegalStateException e) {
            // The source checked this beforehand; if it still fails, nothing from the bank is used.
            log.warn("The groups left over cannot be planned around the stored questions, generating live");
            return new Built(generator.generate(level, progress), List.of(), GenerationJob.Source.GENERATED);
        }
        sourceKnown.accept(GenerationJob.Source.MIXED);
        AssessmentGenerator.GeneratedParts written = generator.generateParts(level, plan, live, progress);

        List<GeneratedAssessment.MultipleChoiceQuestion> stories =
                bank.parts().contains(AssessmentPart.STORY) ? bank.stories() : written.stories();
        List<GeneratedAssessment.MultipleChoiceQuestion> code =
                bank.parts().contains(AssessmentPart.CODE) ? bank.code() : written.code();
        List<GeneratedAssessment.MultipleChoiceQuestion> concepts =
                bank.parts().contains(AssessmentPart.CONCEPT) ? bank.concepts() : written.concepts();
        GeneratedAssessment.CodeReviewQuestion codeReview =
                bank.parts().contains(AssessmentPart.REVIEW) ? bank.codeReview() : written.codeReview();
        GeneratedAssessment.DesignQuestion design =
                bank.parts().contains(AssessmentPart.DESIGN) ? bank.design() : written.design();
        GeneratedAssessment assessment = new GeneratedAssessment(
                List.copyOf(GeneratedAssessment.interleave(stories, code, concepts)), codeReview, design);
        return new Built(assessment, bank.refs(), GenerationJob.Source.MIXED);
    }

    /** Never throws: any failure of the bank means the whole assessment is generated live. */
    private Optional<BankGroups> pickGroups(Seniority level, String username) {
        if (!useBank || username == null) {
            return Optional.empty();
        }
        try {
            Optional<BankGroups> picked = questionSource.pickGroups(level, username,
                    (taken, reserved) -> QuestionPlan.canPlan(level, reserved,
                            EnumSet.complementOf(EnumSet.copyOf(taken))));
            // A set that is not a proper part of the assessment is no hybrid: the instant path handles the whole.
            return picked.filter(groups -> !groups.parts().isEmpty()
                    && groups.parts().size() < AssessmentPart.values().length);
        } catch (RuntimeException e) {
            log.warn("Reading the question bank failed, generating live: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
