package dev.quill.workers;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point for the Quill asynchronous background workers application.
 */
@SpringBootApplication
public class QuillWorkersApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(QuillWorkersApplication.class, args);
    }
}
