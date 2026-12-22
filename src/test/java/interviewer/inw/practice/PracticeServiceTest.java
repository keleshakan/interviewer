package interviewer.inw.practice;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.bank.PracticeBank;
import interviewer.inw.bank.PracticeQuestion;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PracticeServiceTest {

    private final PracticeBank bank = mock(PracticeBank.class);
    private final PracticeService service = new PracticeService(bank);

    private static PracticeQuestion question(long id) {
        return new PracticeQuestion(id, "Collections", null, "", "Question " + id + "?",
                List.of("a", "b", "c", "d"), 2, "Explanation " + id);
    }

    private void bankHolds(int n) {
        List<PracticeQuestion> list = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            list.add(question(100 + i));
        }
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(list);
    }

    private static int status(Runnable call) {
        try {
            call.run();
        } catch (PracticeException e) {
            return e.status();
        }
        return 200;
    }

    @Test
    void aFullSessionHasNoShortfallAndNoMessage() {
        bankHolds(3);

        QuizView view = service.start("ada", "mid", List.of("Collections"), 3).view();

        assertThat(view.requested()).isEqualTo(3);
        assertThat(view.served()).isEqualTo(3);
        assertThat(view.shortfall()).isFalse();
        assertThat(view.message()).isNull();
        assertThat(view.level()).isEqualTo("MID");
        assertThat(view.source()).isEqualTo("PRACTICE");
        assertThat(view.questions()).extracting(QuizView.QuizQuestionView::number).containsExactly(1, 2, 3);
        assertThat(view.questions().getFirst().code()).as("blank code is null").isNull();
    }

    @Test
    void aThinBankServesWhatExistsAndSaysSo() {
        bankHolds(6);

        QuizView view = service.start("ada", "mid", null, 10).view();

        assertThat(view.served()).isEqualTo(6);
        assertThat(view.requested()).isEqualTo(10);
        assertThat(view.shortfall()).isTrue();
        assertThat(view.message()).isEqualTo("Only 6 questions are in the bank for these topics at this level.");
    }

    @Test
    void oneQuestionUsesTheSingular() {
        bankHolds(1);

        assertThat(service.start("ada", "mid", null, 5).view().message())
                .isEqualTo("Only 1 question is in the bank for these topics at this level.");
    }

    @Test
    void anEmptyBankIsAConflictWithTheEmptyCode() {
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of());

        assertThatThrownBy(() -> service.start("ada", "mid", null, 5)).isInstanceOfSatisfying(
                PracticeException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("EMPTY");
                    assertThat(e.getMessage())
                            .isEqualTo("The question bank has no questions for that level and these topics yet.");
                });
    }

    @Test
    void badInputIsRejectedBeforeTheBankIsAsked() {
        assertThat(status(() -> service.start("ada", "expert", null, 5))).isEqualTo(400);
        assertThat(status(() -> service.start("ada", null, null, 5))).isEqualTo(400);
        assertThat(status(() -> service.start("ada", "mid", List.of("Cooking"), 5))).isEqualTo(400);
        assertThat(status(() -> service.start("ada", "mid", java.util.Arrays.asList("Collections", null), 5)))
                .isEqualTo(400);
        assertThat(status(() -> service.start("ada", "mid", null, 0))).isEqualTo(400);
        assertThat(status(() -> service.start("ada", "mid", null, 21))).isEqualTo(400);
        assertThat(status(() -> service.start("ada", "mid", null, -3))).isEqualTo(400);
        verify(bank, never()).pick(any(), any(), anyInt(), any());
    }

    @Test
    void theCountDefaultsToTenAndTwentyIsAllowed() {
        bankHolds(2);

        assertThat(service.start("ada", "mid", null, null).view().requested()).isEqualTo(10);
        assertThat(service.start("ada", "senior", null, 20).view().requested()).isEqualTo(20);
        assertThat(service.start("ada", "junior", null, 1).view().requested()).isEqualTo(1);
    }

    @Test
    void topicNamesAreMatchedInAnyCaseAndAllTopicsWhenEmpty() {
        bankHolds(1);

        service.start("ada", "MID", List.of("collections", " Collections "), 5);
        service.start("ada", "mid", List.of(), 5);

        verify(bank).pick(Seniority.MID, List.of("Collections"), 5, "ada");
        verify(bank).pick(eq(Seniority.MID), org.mockito.ArgumentMatchers.argThat(t -> t.size() > 10), eq(5),
                eq("ada"));
    }

    @Test
    void answeringReturnsTheKeyOfThatQuestionAndMarksItPractised() {
        bankHolds(2);
        QuizSession session = service.start("ada", "mid", null, 2).session();

        QuizView.QuizAnswerResult wrong = service.answer(session, "ada", session.id(), 1, 0);
        QuizView.QuizAnswerResult right = service.answer(session, "ada", session.id(), 2, 2);

        assertThat(wrong.correct()).isFalse();
        assertThat(wrong.correctOptionIndex()).isEqualTo(2);
        assertThat(wrong.explanation()).isEqualTo("Explanation 101");
        assertThat(wrong.answeredCount()).isEqualTo(1);
        assertThat(right.correct()).isTrue();
        assertThat(right.answeredCount()).isEqualTo(2);
        assertThat(right.totalCount()).isEqualTo(2);
        verify(bank).markPracticed("ada", 101L);
        verify(bank).markPracticed("ada", 102L);
    }

    @Test
    void aRepeatedAnswerGetsTheFirstResultAndIsMarkedOnce() {
        bankHolds(2);
        QuizSession session = service.start("ada", "mid", null, 2).session();
        QuizView.QuizAnswerResult first = service.answer(session, "ada", session.id(), 1, 0);
        service.answer(session, "ada", session.id(), 2, 2);

        // The new answer (the right one) is ignored; the count stays what it was at the first answer.
        QuizView.QuizAnswerResult again = service.answer(session, "ada", session.id(), 1, 2);

        assertThat(again).isEqualTo(first);
        assertThat(again.correct()).isFalse();
        assertThat(again.answeredCount()).isEqualTo(1);
        // The answer range is still checked on a repeat.
        assertThat(status(() -> service.answer(session, "ada", session.id(), 1, 9))).isEqualTo(400);
        verify(bank, times(1)).markPracticed("ada", 101L);
        verify(bank, times(2)).markPracticed(eq("ada"), anyLong());
    }

    @Test
    void aTypoDoesNotUseUpTheStartQuota() {
        bankHolds(1);
        PracticeService limited = new PracticeService(bank, mock(UserRepository.class), Clock.systemUTC(), 1);

        assertThat(status(() -> limited.start("ada", "expert", null, 1))).isEqualTo(400);
        assertThat(status(() -> limited.start("ada", "mid", List.of("Cooking"), 1))).isEqualTo(400);
        assertThat(status(() -> limited.start("ada", "mid", null, 99))).isEqualTo(400);
        assertThat(status(() -> limited.start("ada", "mid", null, 1))).isEqualTo(200);
        assertThat(status(() -> limited.start("ada", "mid", null, 1))).isEqualTo(429);
    }

    @Test
    void anEmptyBankStillCountsAgainstTheQuota() {
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of());
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("ada")).thenReturn(java.util.Optional.of(mock(interviewer.inw.user.User.class)));
        PracticeService limited = new PracticeService(bank, users, Clock.systemUTC(), 1);

        assertThat(status(() -> limited.start("ada", "mid", null, 1))).isEqualTo(409);
        assertThat(status(() -> limited.start("ada", "mid", null, 1))).isEqualTo(429);
    }

    @Test
    void aWrongSessionIdOrNoSessionOrAnotherUsersSessionIsAConflictAndMarksNothing() {
        bankHolds(1);
        QuizSession session = service.start("ada", "mid", null, 1).session();

        assertThat(status(() -> service.answer(session, "ada", "another-id", 1, 0))).isEqualTo(409);
        assertThat(status(() -> service.answer(null, "ada", session.id(), 1, 0))).isEqualTo(409);
        assertThat(status(() -> service.answer(session, "eve", session.id(), 1, 0))).isEqualTo(409);
        verify(bank, never()).markPracticed(any(), anyLong());
    }

    @Test
    void numbersAndAnswersOutOfRangeAreBadRequestsAndDoNotUseUpTheQuestion() {
        bankHolds(2);
        QuizSession session = service.start("ada", "mid", null, 2).session();

        assertThat(status(() -> service.answer(session, "ada", session.id(), 0, 0))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), 3, 0))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), 1, -1))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), 1, 4))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), null, 1))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), 1, null))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", null, 1, 1))).isEqualTo(400);
        assertThat(status(() -> service.answer(session, "ada", session.id(), 1, 3))).isEqualTo(200);
        verify(bank, times(1)).markPracticed(eq("ada"), anyLong());
    }

    /** A clock the test can move. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-12-22T10:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void the31stStartInAnHourIs429AndItWorksAgainAfterTheHour() {
        bankHolds(1);
        MovableClock clock = new MovableClock();
        PracticeService limited = new PracticeService(bank, mock(UserRepository.class), clock, 30);
        for (int i = 0; i < 30; i++) {
            limited.start("ada", "mid", null, 1);
            clock.advance(Duration.ofSeconds(1));
        }

        assertThatThrownBy(() -> limited.start("ada", "mid", null, 1)).isInstanceOfSatisfying(PracticeException.class,
                e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.getMessage()).isEqualTo("Too many practice sessions started. Please try again later.");
                });
        // Another user is not affected.
        assertThat(limited.start("eve", "mid", null, 1)).isNotNull();

        clock.advance(Duration.ofMinutes(61));
        assertThat(limited.start("ada", "mid", null, 1)).isNotNull();
    }

    @Test
    void aUserWhoNoLongerExistsIsUnknownNotAnEmptyBank() {
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of());
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername("ghost")).thenReturn(java.util.Optional.empty());
        PracticeService withUsers = new PracticeService(bank, users, Clock.systemUTC(), 30);

        assertThatThrownBy(() -> withUsers.start("ghost", "mid", null, 1)).isInstanceOf(UnknownUserException.class);
    }

    @Test
    void moreTopicsThanExistIsABadRequest() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i <= interviewer.inw.assessment.AssessmentSchema.TOPICS.size(); i++) {
            many.add("Collections");
        }

        assertThat(status(() -> service.start("ada", "mid", many, 5))).isEqualTo(400);
        verify(bank, never()).pick(any(), any(), anyInt(), any());
    }
}
