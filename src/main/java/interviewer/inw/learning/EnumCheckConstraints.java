package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import jakarta.persistence.EntityManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Keeps the database's check constraints on enum columns in step with the Java enums.
 *
 * <p>When Hibernate creates a table it adds a check constraint listing the allowed values of every
 * {@code @Enumerated(STRING)} column, but {@code ddl-auto: update} never changes it afterwards. A new enum value
 * (such as {@link AnswerType#SECOND_CODING}) is then rejected by the database. On startup, after Hibernate has updated
 * the schema, this drops each such constraint and adds it again with the current values.
 */
@Component
public class EnumCheckConstraints implements InitializingBean {

    /** An enum column and the enum whose names it stores; the constraint is named as PostgreSQL names it. */
    record EnumColumn(String table, String column, Class<? extends Enum<?>> type) {

        String constraint() {
            return table + "_" + column + "_check";
        }
    }

    static final List<EnumColumn> COLUMNS = List.of(
            new EnumColumn("answer_evaluations", "type", AnswerType.class),
            new EnumColumn("answer_evaluations", "status", GradingStatus.class),
            new EnumColumn("assessment_results", "seniority", Seniority.class),
            new EnumColumn("bank_mc_questions", "seniority", Seniority.class),
            new EnumColumn("bank_coding_questions", "seniority", Seniority.class));

    private static final Logger log = LoggerFactory.getLogger(EnumCheckConstraints.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /** Takes the {@link EntityManagerFactory} only so it runs after Hibernate has created or updated the tables. */
    public EnumCheckConstraints(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                EntityManagerFactory entityManagerFactory) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public void afterPropertiesSet() {
        for (EnumColumn column : COLUMNS) {
            try {
                // Drop and add in one transaction, so a failure never leaves the column without its constraint.
                transactionTemplate.executeWithoutResult(status -> {
                    if (isNativeEnum(column)) {
                        jdbcTemplate.execute(toVarchar(column));
                    }
                    statements(column).forEach(jdbcTemplate::execute);
                });
            } catch (DataAccessException e) {
                log.warn("Could not update the check constraint {}; inserting a new {} value may fail",
                        column.constraint(), column.type().getSimpleName(), e);
            }
        }
    }

    /**
     * Whether the column has the database's own ENUM type. Hibernate creates enum columns that way on H2: the allowed
     * values are then part of the column type, and a new value is rejected whatever the check constraint says.
     * PostgreSQL never reports {@code ENUM} here (Hibernate uses VARCHAR with a check constraint there).
     */
    private boolean isNativeEnum(EnumColumn column) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE LOWER(TABLE_NAME) = ? AND LOWER(COLUMN_NAME) = ?"
                        + " AND UPPER(DATA_TYPE) = 'ENUM'",
                Integer.class, column.table(), column.column());
        return count != null && count > 0;
    }

    /** Turns a native ENUM column into VARCHAR, as on PostgreSQL, so the check constraint decides the values. */
    static String toVarchar(EnumColumn column) {
        return "ALTER TABLE " + column.table() + " ALTER COLUMN " + column.column() + " SET DATA TYPE VARCHAR(255)";
    }

    /** The SQL that replaces the column's constraint with one that allows exactly the enum's current values. */
    static List<String> statements(EnumColumn column) {
        String values = Arrays.stream(column.type().getEnumConstants())
                .map(value -> "'" + value.name() + "'")
                .collect(Collectors.joining(", "));
        return List.of(
                "ALTER TABLE " + column.table() + " DROP CONSTRAINT IF EXISTS " + column.constraint(),
                "ALTER TABLE " + column.table() + " ADD CONSTRAINT " + column.constraint()
                        + " CHECK (" + column.column() + " IN (" + values + "))");
    }
}
