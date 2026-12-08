package interviewer.inw.learning;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AnswerEvaluationRepository extends JpaRepository<AnswerEvaluation, Long> {

    List<AnswerEvaluation> findByResult_Id(Long resultId);

    /** Moves every evaluation with status {@code from} to {@code to}; returns how many changed. */
    @Modifying
    @Query("update AnswerEvaluation e set e.status = :to where e.status = :from")
    int changeStatus(@Param("from") GradingStatus from, @Param("to") GradingStatus to);
}
