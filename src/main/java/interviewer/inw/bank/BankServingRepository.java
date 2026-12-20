package interviewer.inw.bank;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.Set;

public interface BankServingRepository extends JpaRepository<BankServing, Long> {

    /** The ids of the questions of this type that the user was served. */
    @Query("select s.questionId from BankServing s where s.user.id = :userId and s.questionType = :type")
    Set<Long> servedIds(@Param("userId") Long userId, @Param("type") String type);

    @Query("select s from BankServing s where s.user.id = :userId and s.questionType = :type "
            + "and s.questionId = :questionId")
    Optional<BankServing> findByUserIdAndQuestionTypeAndQuestionId(@Param("userId") Long userId,
                                                                   @Param("type") String type,
                                                                   @Param("questionId") long questionId);
}
