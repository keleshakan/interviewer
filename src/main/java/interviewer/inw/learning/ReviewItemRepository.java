package interviewer.inw.learning;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ReviewItemRepository extends JpaRepository<ReviewItem, Long> {

    Optional<ReviewItem> findByUserIdAndContentHash(Long userId, String contentHash);

    /** Only the owner's item: another user's id looks like a missing one. */
    Optional<ReviewItem> findByIdAndUserId(Long id, Long userId);

    long countByUserId(Long userId);

    long countByUserIdAndDueAtLessThanEqual(Long userId, Instant now);

    /** Due items, the one waiting longest first; the page size is the cap. */
    @Query("select r from ReviewItem r where r.user.id = :userId and r.dueAt <= :now order by r.dueAt asc, r.id asc")
    List<ReviewItem> findDue(@Param("userId") Long userId, @Param("now") Instant now, Pageable page);

    /** The earliest due time that is still in the future, or null. */
    @Query("select min(r.dueAt) from ReviewItem r where r.user.id = :userId and r.dueAt > :now")
    Instant findNextDueAfter(@Param("userId") Long userId, @Param("now") Instant now);

    /** Rows of (box, number of items). */
    @Query("select r.leitnerBox, count(r) from ReviewItem r where r.user.id = :userId group by r.leitnerBox")
    List<Object[]> countPerBox(@Param("userId") Long userId);
}
