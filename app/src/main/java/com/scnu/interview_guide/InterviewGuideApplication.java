package com.scnu.interview_guide;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class InterviewGuideApplication {

    public static void main(String[] args) {
        SpringApplication.run(InterviewGuideApplication.class, args);
    }

}
