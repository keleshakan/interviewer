package interviewer.inw.learning;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Replacing an outdated enum check constraint, on an in-memory H2 database. */
class EnumCheckConstraintsTest {

    @Test
    void anOldConstraintIsReplacedSoNewEnumValuesCanBeStored() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:enum-check;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        // The tables as Hibernate created them before SECOND_CODING existed.
        jdbc.execute("CREATE TABLE answer_evaluations (type VARCHAR(20), status VARCHAR(20), "
                + "CONSTRAINT answer_evaluations_type_check CHECK (type IN ('CODING', 'CLASSIC')))");
        jdbc.execute("CREATE TABLE assessment_results (seniority VARCHAR(20))");
        jdbc.execute("CREATE TABLE bank_mc_questions (seniority VARCHAR(20))");
        jdbc.execute("CREATE TABLE bank_coding_questions (seniority VARCHAR(20))");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO answer_evaluations (type, status) VALUES ('SECOND_CODING', 'PENDING')"))
                .isInstanceOf(DataIntegrityViolationException.class);

        new EnumCheckConstraints(jdbc, new DataSourceTransactionManager(dataSource), null).afterPropertiesSet();

        jdbc.update("INSERT INTO answer_evaluations (type, status) VALUES ('SECOND_CODING', 'PENDING')");
        jdbc.update("INSERT INTO answer_evaluations (type, status) VALUES ('CLASSIC', 'DONE')");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO answer_evaluations (type, status) VALUES ('UNKNOWN', 'PENDING')"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO answer_evaluations (type, status) VALUES ('CODING', 'LOST')"))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("INSERT INTO assessment_results (seniority) VALUES ('SENIOR')");
        for (String table : new String[] {"bank_mc_questions", "bank_coding_questions"}) {
            jdbc.update("INSERT INTO " + table + " (seniority) VALUES ('MID')");
            assertThatThrownBy(() -> jdbc.update("INSERT INTO " + table + " (seniority) VALUES ('EXPERT')"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM answer_evaluations", Integer.class)).isEqualTo(2);
    }

    @Test
    void theConstraintAllowsExactlyTheEnumsValues() {
        EnumCheckConstraints.EnumColumn type = EnumCheckConstraints.COLUMNS.getFirst();

        assertThat(EnumCheckConstraints.statements(type)).containsExactly(
                "ALTER TABLE answer_evaluations DROP CONSTRAINT IF EXISTS answer_evaluations_type_check",
                "ALTER TABLE answer_evaluations ADD CONSTRAINT answer_evaluations_type_check "
                        + "CHECK (type IN ('CODING', 'SECOND_CODING', 'CLASSIC'))");
    }
}
