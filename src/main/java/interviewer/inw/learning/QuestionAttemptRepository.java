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
}
