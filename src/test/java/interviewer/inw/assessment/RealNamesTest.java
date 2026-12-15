package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RealNamesTest {

    @Test
    void realCompaniesAndAppsAreReplacedConsistently() {
        String text = "You work at Spotify. Spotify's playlist service calls SpotifyClient, like Netflix and Uber do.";

        String replaced = RealNames.replace(text);

        assertThat(RealNames.contains(text)).isTrue();
        assertThat(RealNames.contains(replaced)).isFalse();
        assertThat(replaced).doesNotContain("Spotify").doesNotContain("Netflix").doesNotContain("Uber");
        String spotify = RealNames.replace("Spotify");
        assertThat(RealNames.INVENTED).contains(spotify);
        assertThat(replaced).startsWith("You work at " + spotify + ". " + spotify + "'s playlist service calls "
                + spotify + "Client");
    }

    @Test
    void technologiesNamedAfterACompanyAndOrdinaryWordsAreKept() {
        for (String text : List.of("Files are stored in Amazon S3 and messages in Amazon SQS.",
                "The service registers with Netflix Eureka.", "It uses Google Guava's ImmutableList.",
                "The data is in Microsoft SQL Server.", "Build an uber-jar with the Gradle shadow plugin.",
                "The stripe of the RAID array failed.", "A music streaming app called Brightwave.",
                "Java, Spring Boot, PostgreSQL and Kafka.")) {
            assertThat(RealNames.contains(text)).as(text).isFalse();
            assertThat(RealNames.replace(text)).isEqualTo(text);
        }
        assertThat(RealNames.replace(null)).isNull();
    }

    @Test
    void theBareCompanyNamesAreStillReplaced() {
        assertThat(RealNames.contains("an online shop like Amazon")).isTrue();
        assertThat(RealNames.contains("Google's search page")).isTrue();
        assertThat(RealNames.contains("a ride booked on Uber")).isTrue();
    }

    @Test
    void inventedNamesAreDistinctSingleWordsAndNotReal() {
        assertThat(RealNames.INVENTED).doesNotHaveDuplicates()
                .allSatisfy(name -> assertThat(name).matches("[A-Z][a-z]+"))
                .noneMatch(RealNames::contains)
                .hasSizeGreaterThanOrEqualTo(AssessmentSchema.STORY_QUESTIONS);
    }
}
