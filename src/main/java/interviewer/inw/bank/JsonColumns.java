package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedAssessment;
import jakarta.persistence.AttributeConverter;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/** Stores small lists as JSON text in one column, so the bank needs no child tables. */
public final class JsonColumns {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private JsonColumns() {
    }

    private static <T> String write(List<T> list) {
        return list == null ? null : MAPPER.writeValueAsString(list);
    }

    private static <T> List<T> read(String json, TypeReference<List<T>> type) {
        if (json == null) {
            return null;
        }
        try {
            return MAPPER.readValue(json, type);
        } catch (JacksonException e) {
            throw new IllegalStateException("A bank column does not hold valid JSON", e);
        }
    }

    /** Public with a public constructor: Hibernate creates the converters itself. */
    public static class Strings implements AttributeConverter<List<String>, String> {
        @Override
        public String convertToDatabaseColumn(List<String> attribute) {
            return write(attribute);
        }

        @Override
        public List<String> convertToEntityAttribute(String dbData) {
            return read(dbData, new TypeReference<>() { });
        }
    }

    public static class Examples implements AttributeConverter<List<GeneratedAssessment.Example>, String> {
        @Override
        public String convertToDatabaseColumn(List<GeneratedAssessment.Example> attribute) {
            return write(attribute);
        }

        @Override
        public List<GeneratedAssessment.Example> convertToEntityAttribute(String dbData) {
            return read(dbData, new TypeReference<>() { });
        }
    }

    public static class TestCases implements AttributeConverter<List<GeneratedAssessment.TestCase>, String> {
        @Override
        public String convertToDatabaseColumn(List<GeneratedAssessment.TestCase> attribute) {
            return write(attribute);
        }

        @Override
        public List<GeneratedAssessment.TestCase> convertToEntityAttribute(String dbData) {
            return read(dbData, new TypeReference<>() { });
        }
    }
}
