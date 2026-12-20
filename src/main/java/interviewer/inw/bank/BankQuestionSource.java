package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentPart;
import interviewer.inw.assessment.BankGroups;
import interviewer.inw.assessment.BankPick;
import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.QuestionRef;
import interviewer.inw.assessment.QuestionSource;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Builds assessments from the stored questions. Only the chosen questions are read in full; the hidden harness,
 * reference solution and tests of a coding question stay in the server-side {@link GeneratedAssessment}, exactly as
 * with a generated one.
 *
 * <p>Not transactional as a whole on purpose: on PostgreSQL a failed insert (a concurrent serve of the same question)
 * aborts its transaction, so every servings row is written in its own transaction.
 */
@Service
public class BankQuestionSource implements QuestionSource {

    private static final Logger log = LoggerFactory.getLogger(BankQuestionSource.class);

    private final BankMultipleChoiceRepository multipleChoice;
    private final BankCodingQuestionRepository coding;
    private final BankServingRepository servings;
    private final UserRepository users;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final int maxSeen;
    /** A supplier, because a {@code ThreadLocalRandom} must not be shared between threads. */
    private final Supplier<Random> random;

    @Autowired
    public BankQuestionSource(BankMultipleChoiceRepository multipleChoice, BankCodingQuestionRepository coding,
                              BankServingRepository servings, UserRepository users, Clock clock,
                              PlatformTransactionManager transactionManager,
                              @Value("${assessment.bank.max-seen:3}") int maxSeen) {
        this(multipleChoice, coding, servings, users, clock, transactionManager, maxSeen, ThreadLocalRandom::current);
    }

    BankQuestionSource(BankMultipleChoiceRepository multipleChoice, BankCodingQuestionRepository coding,
                       BankServingRepository servings, UserRepository users, Clock clock,
                       PlatformTransactionManager transactionManager, int maxSeen, Supplier<Random> random) {
        this.multipleChoice = multipleChoice;
        this.coding = coding;
        this.servings = servings;
        this.users = users;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
        this.maxSeen = maxSeen;
        this.random = random;
    }

    @Override
    public Optional<BankPick> pickFull(Seniority level, String username) {
        try {
            Optional<User> user = username == null ? Optional.empty() : users.findByUsername(username);
            if (user.isEmpty()) {
                return Optional.empty();
            }
            List<McRef> mcRefs = multipleChoice.refs(level);
            List<CodingRef> codingRefs = coding.refs(level);
            if (mcRefs.size() < BankAssembler.STORY + BankAssembler.CODE + BankAssembler.CONCEPT
                    || codingRefs.size() < BankAssembler.CODING) {
                return Optional.empty();
            }
            Long userId = user.get().getId();
            Random rnd = random.get();
            Optional<BankAssembler.Selection> selection = BankAssembler.select(mcRefs, codingRefs,
                    servings.servedIds(userId, BankServing.MC), servings.servedIds(userId, BankServing.CODING),
                    maxSeen, rnd);
            if (selection.isEmpty()) {
                return Optional.empty();
            }
            return load(selection.get(), AssessmentPart.all(), rnd).map(groups -> new BankPick(
                    new GeneratedAssessment(
                            List.copyOf(GeneratedAssessment.interleave(groups.stories(), groups.code(),
                                    groups.concepts())),
                            List.copyOf(groups.coding())),
                    groups.refs(), groups.seen()));
        } catch (RuntimeException e) {
            log.warn("Reading the question bank failed, generating live: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public Optional<BankGroups> pickGroups(Seniority level, String username,
                                           BiPredicate<Set<AssessmentPart>, Set<String>> plannable) {
        try {
            Optional<User> user = username == null ? Optional.empty() : users.findByUsername(username);
            if (user.isEmpty()) {
                return Optional.empty();
            }
            List<McRef> mcRefs = multipleChoice.refs(level);
            List<CodingRef> codingRefs = coding.refs(level);
            Long userId = user.get().getId();
            Set<Long> servedMc = servings.servedIds(userId, BankServing.MC);
            Set<Long> servedCoding = servings.servedIds(userId, BankServing.CODING);
            Map<Long, String> topicOf = mcRefs.stream().collect(Collectors.toMap(McRef::id, McRef::topic));
            Random rnd = random.get();
            for (Set<AssessmentPart> subset : AssessmentPart.partialSubsets()) {
                Optional<BankAssembler.Selection> selection = BankAssembler.select(mcRefs, codingRefs, servedMc,
                        servedCoding, maxSeen, subset, rnd);
                if (selection.isEmpty()) {
                    continue;
                }
                BankAssembler.Selection chosen = selection.get();
                Set<String> reserved = new HashSet<>();
                for (List<Long> ids : List.of(chosen.story(), chosen.code(), chosen.concept())) {
                    ids.forEach(id -> reserved.add(topicOf.get(id)));
                }
                if (plannable.test(subset, reserved)) {
                    return load(chosen, subset, rnd);
                }
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Reading the question bank failed, generating live: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Optional<BankGroups> load(BankAssembler.Selection selection, Set<AssessmentPart> parts, Random rnd) {
        List<Long> mcIds = new ArrayList<>();
        mcIds.addAll(selection.story());
        mcIds.addAll(selection.code());
        mcIds.addAll(selection.concept());
        Map<Long, BankMultipleChoice> mcRows = multipleChoice.findAllById(mcIds).stream()
                .collect(Collectors.toMap(BankMultipleChoice::getId, Function.identity()));
        Map<Long, BankCodingQuestion> codingRows = coding.findAllById(selection.coding()).stream()
                .collect(Collectors.toMap(BankCodingQuestion::getId, Function.identity()));
        if (mcRows.size() != mcIds.size() || codingRows.size() != selection.coding().size()) {
            return Optional.empty();
        }
        List<MultipleChoiceQuestion> stories = mapMc(selection.story(), mcRows, rnd);
        List<MultipleChoiceQuestion> code = mapMc(selection.code(), mcRows, rnd);
        List<MultipleChoiceQuestion> concepts = mapMc(selection.concept(), mcRows, rnd);
        List<CodingQuestion> codingQuestions = new ArrayList<>(
                selection.coding().stream().map(id -> toCoding(codingRows.get(id))).toList());
        Collections.shuffle(codingQuestions, rnd);

        List<QuestionRef> refs = new ArrayList<>();
        mcIds.forEach(id -> refs.add(new QuestionRef(QuestionRef.MC, id)));
        selection.coding().forEach(id -> refs.add(new QuestionRef(QuestionRef.CODING, id)));
        return Optional.of(new BankGroups(Set.copyOf(parts), stories, code, concepts, List.copyOf(codingQuestions),
                List.copyOf(refs), selection.seen()));
    }

    private static List<MultipleChoiceQuestion> mapMc(List<Long> ids, Map<Long, BankMultipleChoice> rows,
                                                      Random rnd) {
        return ids.stream().map(id -> toMultipleChoice(rows.get(id), rnd)).toList();
    }

    /** The options are shuffled again every time, so the same stored question does not keep one answer position. */
    static MultipleChoiceQuestion toMultipleChoice(BankMultipleChoice row, Random random) {
        List<String> options = new ArrayList<>(row.getWrongAnswers());
        options.add(row.getCorrectAnswer());
        Collections.shuffle(options, random);
        return new MultipleChoiceQuestion(row.getTopic(), row.getScenario(), row.getCode(), row.getQuestion(),
                List.copyOf(options), options.indexOf(row.getCorrectAnswer()), row.getExplanation());
    }

    /** Lists are copied because the session needs serializable, immutable ones. */
    static CodingQuestion toCoding(BankCodingQuestion row) {
        return new CodingQuestion(row.getTitle(), row.getDifficulty(), row.getDescription(),
                List.copyOf(row.getParameterNames()), List.copyOf(row.getExamples()), row.getConstraints(),
                row.getStarterCode(), row.getHarness(), row.getReferenceSolution(), List.copyOf(row.getTestCases()));
    }

    @Override
    public void markServed(String username, List<QuestionRef> refs) {
        if (username == null || refs == null || refs.isEmpty()) {
            return;
        }
        try {
            Optional<User> user = users.findByUsername(username);
            if (user.isEmpty()) {
                return;
            }
            Instant now = clock.instant();
            for (QuestionRef ref : refs) {
                recordServing(user.get(), ref, now);
            }
            List<Long> mcIds = idsOf(refs, QuestionRef.MC);
            List<Long> codingIds = idsOf(refs, QuestionRef.CODING);
            transactions.executeWithoutResult(status -> {
                if (!mcIds.isEmpty()) {
                    multipleChoice.markUsed(mcIds, now);
                }
                if (!codingIds.isEmpty()) {
                    coding.markUsed(codingIds, now);
                }
            });
        } catch (RuntimeException e) {
            log.warn("Recording the served bank questions failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Inserts the row or, when it exists (also after a concurrent insert of the same triple), counts one more serve. */
    private void recordServing(User user, QuestionRef ref, Instant now) {
        try {
            transactions.executeWithoutResult(status -> upsert(user, ref, now));
        } catch (DataIntegrityViolationException e) {
            // Another request inserted the same row first; this one is then an update.
            transactions.executeWithoutResult(status -> upsert(user, ref, now));
        }
    }

    private void upsert(User user, QuestionRef ref, Instant now) {
        Optional<BankServing> existing = servings.findByUserIdAndQuestionTypeAndQuestionId(user.getId(), ref.type(),
                ref.id());
        if (existing.isPresent()) {
            existing.get().served(now);
        } else {
            servings.saveAndFlush(new BankServing(user, ref.type(), ref.id(), now));
        }
    }

    private static List<Long> idsOf(List<QuestionRef> refs, String type) {
        return refs.stream().filter(ref -> type.equals(ref.type())).map(QuestionRef::id).toList();
    }
}
