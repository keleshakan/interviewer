package interviewer.inw.learning;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface AssessmentResultRepository extends JpaRepository<AssessmentResult, Long> {

    /** All of a user's results with their evaluations loaded in the same query, for computing points. */
    @Query("""
            select distinct r from AssessmentResult r left join fetch r.evaluations
            where r.user.id = :userId
            """)
    List<AssessmentResult> findAllWithEvaluationsForUser(@Param("userId") Long userId);

    /**
     * The ids of a user's newest results, newest first. Ids first, then {@link #findAllWithEvaluationsByIdIn}: a
     * limit on a fetch join would be applied in memory, after loading every row.
     */
    @Query("""
            select r.id from AssessmentResult r where r.user.id = :userId
            order by r.completedAt desc, r.id desc
            """)
    List<Long> findNewestIdsForUser(@Param("userId") Long userId, Pageable page);

    /** The given results with their evaluations; the order is up to the caller. */
    @Query("""
            select distinct r from AssessmentResult r left join fetch r.evaluations
            where r.id in :ids
            """)
    List<AssessmentResult> findAllWithEvaluationsByIdIn(@Param("ids") Collection<Long> ids);

    /** The progress page's results: only the columns it needs, oldest first. */
    @Query("""
            select new interviewer.inw.learning.Trends$ResultRow(r.id, r.completedAt, r.seniority, r.correctCount,
                r.totalCount, r.multipleChoiceSeconds, r.codeReviewSeconds, r.designSeconds)
            from AssessmentResult r where r.user.id = :userId
            order by r.completedAt asc, r.id asc
            """)
    List<Trends.ResultRow> findTrendRowsForUser(@Param("userId") Long userId);

    /** The grades of the same results, without answer or feedback text. */
    @Query("""
            select new interviewer.inw.learning.Trends$EvaluationRow(e.result.id, e.type, e.status, e.score)
            from AnswerEvaluation e where e.result.user.id = :userId
            """)
    List<Trends.EvaluationRow> findTrendEvaluationsForUser(@Param("userId") Long userId);
}
