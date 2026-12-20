package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface BankCodingQuestionRepository extends JpaRepository<BankCodingQuestion, Long> {

    boolean existsByContentHash(String contentHash);

    /** Rows of (seniority, pattern, count) for the questions that are not retired. */
    @Query("""
            select q.seniority, q.pattern, count(q) from BankCodingQuestion q
            where q.retired = false group by q.seniority, q.pattern
            """)
    List<Object[]> countByLevelAndPattern();

    long countByRetiredTrue();

    /** The newest questions, for the near-duplicate check. */
    List<BankCodingQuestion> findTop300BySeniorityAndPatternAndRetiredFalseOrderByIdDesc(Seniority seniority,
                                                                                      String pattern);

    /** Only what selection needs, for every question of the level that is not retired. */
    @Query("select new interviewer.inw.bank.CodingRef(q.id, q.pattern, q.timesUsed) from BankCodingQuestion q "
            + "where q.seniority = :level and q.retired = false")
    List<CodingRef> refs(@Param("level") Seniority level);

    /** Counts the use of the questions once, atomically. */
    @Modifying
    @Query("update BankCodingQuestion q set q.timesUsed = q.timesUsed + 1, q.lastUsedAt = :now where q.id in :ids")
    int markUsed(@Param("ids") Collection<Long> ids, @Param("now") Instant now);
}
