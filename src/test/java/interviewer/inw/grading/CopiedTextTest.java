package interviewer.inw.grading;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CopiedTextTest {

    private static final String STORY = """
            You are a senior engineer at Northwind Pay, which processes card payments for 300 online shops.

            After a two-hour outage last month, the CTO, Elena, wants the service split into microservices before
            Black Friday, eight weeks away. Aisha, your tech lead, worries about losing transactional consistency.""";
    private static final String QUESTION = "What would you recommend to Elena, and how would you reduce the risk?";

    @Test
    void aPastedQuestionAndStoryIsMostlyCopied() {
        CopiedText.Result result = CopiedText.analyze(STORY + "\n\n" + QUESTION, STORY, QUESTION);

        assertThat(result.ownWords()).isZero();
        assertThat(result.mostlyCopied()).isTrue();
    }

    @Test
    void caseLineBreaksAndPunctuationDoNotHideACopy() {
        String pasted = "after a two hour outage last month the cto elena wants the service split into microservices "
                + "before black friday!!! eight weeks away";

        assertThat(CopiedText.analyze(pasted, STORY, QUESTION).mostlyCopied()).isTrue();
    }

    @Test
    void anAnswerInTheCandidatesOwnWordsIsNotTouched() {
        String answer = "I would not split everything before Black Friday. Extract one low-risk service first, keep "
                + "payments in the monolith with its local transactions, and add idempotency keys plus an outbox.";

        CopiedText.Result result = CopiedText.analyze(answer, STORY, QUESTION);

        assertThat(result.copiedWords()).isZero();
        assertThat(result.markedAnswer()).isEqualTo(answer);
        assertThat(result.mostlyCopied()).isFalse();
    }

    @Test
    void copiedPassagesAreReplacedAndTheOwnTextKept() {
        String answer = "The story says: the CTO, Elena, wants the service split into microservices before Black "
                + "Friday. I disagree, because a rewrite eight weeks before the busiest day risks another outage; "
                + "I would add monitoring and a circuit breaker first and split one module afterwards.";

        CopiedText.Result result = CopiedText.analyze(answer, STORY, QUESTION);

        assertThat(result.markedAnswer())
                .startsWith("The story says: " + CopiedText.MARKER + ". I disagree, because")
                .doesNotContain("wants the service split");
        assertThat(result.mostlyCopied()).isFalse();
    }

    @Test
    void shortSharedPhrasesAreNotCopies() {
        // "the service split into microservices" is 5 words, below the run length.
        String answer = "Keeping the service split into microservices later is safer than doing it in a hurry now.";

        assertThat(CopiedText.analyze(answer, STORY, QUESTION).copiedWords()).isZero();
    }

    @Test
    void aShortOwnSentenceAfterAPasteIsStillMostlyCopied() {
        CopiedText.Result result = CopiedText.analyze(STORY + "\nI agree with Aisha.", STORY, QUESTION);

        assertThat(result.ownWords()).isEqualTo(4);
        assertThat(result.mostlyCopied()).isTrue();
    }
}
