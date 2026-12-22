package interviewer.inw.learning;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface QuestionAttemptRepository extends JpaRepository<QuestionAttempt, Long> {

    /** All of a user's answered questions, newest assessment first, with their result loaded in the same query. */
    @Query("""
            select a from QuestionAttempt a join fetch a.result r
            where r.user.id = :userId
            order by r.completedAt desc, a.questionNumber asc
            """)
    List<QuestionAttempt> findAllForUser(@Param("userId") Long userId);

    /** The user's own attempts among these ids, so a review item can never load someone else's snapshot. */
    @Query("select a from QuestionAttempt a where a.id in :ids and a.result.user.id = :userId")
    List<QuestionAttempt> findByIdsForUser(@Param("ids") List<Long> ids, @Param("userId") Long userId);

    /** The same attempts for the progress page: topic and outcome only, oldest assessment first. */
    @Query("""
            select new interviewer.inw.learning.Trends$AttemptRow(a.result.id, a.topic, a.correct)
            from QuestionAttempt a where a.result.user.id = :userId
            order by a.result.completedAt asc, a.result.id asc, a.questionNumber asc
            """)
    List<Trends.AttemptRow> findTrendRowsForUser(@Param("userId") Long userId);
}
