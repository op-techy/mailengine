package com.mailengine.mailengine.exception;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

    @Test
    void unexpectedErrorIsLoggedWithItsStackTraceButNotShownToTheClient(CapturedOutput output) {
        var response = new GlobalExceptionHandler().handleAll(new IllegalStateException("database exploded"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().message()).doesNotContain("database exploded");
        assertThat(output).contains("Unhandled exception")
                .contains("java.lang.IllegalStateException: database exploded")
                .contains("at com.mailengine.mailengine.exception.GlobalExceptionHandlerTest");
    }
}
