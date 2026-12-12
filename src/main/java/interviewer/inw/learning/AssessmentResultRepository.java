package interviewer.inw.learning;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AssessmentResultRepository extends JpaRepository<AssessmentResult, Long> {

    /** All of a user's results with their evaluations loaded in the same query, for computing points. */
    @Query("""
            select distinct r from AssessmentResult r left join fetch r.evaluations
            where r.user.id = :userId
            """)
    List<AssessmentResult> findAllWithEvaluationsForUser(@Param("userId") Long userId);
}
