package interviewer.inw;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

@SpringBootApplication
public class InterviewerApplication {

	public static void main(String[] args) {
		SpringApplication.run(InterviewerApplication.class, args);
	}

	/** The current time, as a bean so tests can replace it (assessment time limits). */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
