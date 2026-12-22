package interviewer.inw.bank;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface BankServingRepository extends JpaRepository<BankServing, Long> {

    /** The ids of the questions of this type that the user was served. */
    @Query("select s.questionId from BankServing s where s.user.id = :userId and s.questionType = :type")
    Set<Long> servedIds(@Param("userId") Long userId, @Param("type") String type);

    /** Rows of (question id, times served) for the given types, so practice can prefer what the user saw least. */
    @Query("select s.questionId, s.timesServed from BankServing s where s.user.id = :userId "
            + "and s.questionType in :types")
    List<Object[]> servedCounts(@Param("userId") Long userId, @Param("types") Collection<String> types);

    @Query("select s from BankServing s where s.user.id = :userId and s.questionType = :type "
            + "and s.questionId = :questionId")
    Optional<BankServing> findByUserIdAndQuestionTypeAndQuestionId(@Param("userId") Long userId,
                                                                   @Param("type") String type,
                                                                   @Param("questionId") long questionId);
}
