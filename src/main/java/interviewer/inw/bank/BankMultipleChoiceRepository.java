package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface BankMultipleChoiceRepository extends JpaRepository<BankMultipleChoice, Long> {

    boolean existsByContentHash(String contentHash);

    /** Rows of (seniority, group, topic, count) for the questions that are not retired. */
    @Query("""
            select q.seniority, q.questionGroup, q.topic, count(q) from BankMultipleChoice q
            where q.retired = false group by q.seniority, q.questionGroup, q.topic
            """)
    List<Object[]> countByLevelGroupAndTopic();

    long countByRetiredTrue();

    /** The newest questions, for the near-duplicate check. */
    List<BankMultipleChoice> findTop300BySeniorityAndTopicAndRetiredFalseOrderByIdDesc(Seniority seniority,
                                                                                    String topic);

    /** Only what selection needs, for every question of the level that is not retired. */
    @Query("select new interviewer.inw.bank.McRef(q.id, q.questionGroup, q.kind, q.asksWhatIsWrong, q.topic, "
            + "q.timesUsed) from BankMultipleChoice q where q.seniority = :level and q.retired = false")
    List<McRef> refs(@Param("level") Seniority level);

    /** The same projection for practice: one level, only the chosen topics. */
    @Query("select new interviewer.inw.bank.McRef(q.id, q.questionGroup, q.kind, q.asksWhatIsWrong, q.topic, "
            + "q.timesUsed) from BankMultipleChoice q where q.seniority = :level and q.topic in :topics "
            + "and q.retired = false")
    List<McRef> practiceRefs(@Param("level") Seniority level, @Param("topics") Collection<String> topics);

    /** Counts the use of the questions once, atomically. */
    @Modifying
    @Query("update BankMultipleChoice q set q.timesUsed = q.timesUsed + 1, q.lastUsedAt = :now where q.id in :ids")
    int markUsed(@Param("ids") Collection<Long> ids, @Param("now") Instant now);
}
