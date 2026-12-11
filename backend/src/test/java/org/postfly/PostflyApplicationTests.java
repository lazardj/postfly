package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class PostflyApplicationTests {

    @Autowired private MockMvcTester mvc;

    @Autowired
    @Qualifier("applicationTaskExecutor")
    private AsyncTaskExecutor taskExecutor;

    @Test
    void healthIsPublicAndUp() {
        assertThat(mvc.get().uri("/actuator/health"))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.status")
                .isEqualTo("UP");
    }

    @Test
    void adminApiRejectsAnonymousRequests() {
        assertThat(mvc.get().uri("/api/sources")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void otherActuatorEndpointsAreClosed() {
        assertThat(mvc.get().uri("/actuator/env")).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void pathsOutsideTheApiAreNotBlockedBySecurity() {
        // Nothing is served here yet, so "not found" proves the request got past security.
        assertThat(mvc.get().uri("/some-ui-page")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void virtualThreadsAreEnabled() throws Exception {
        assertThat(taskExecutor.submit(() -> Thread.currentThread().isVirtual()).get()).isTrue();
    }
}
