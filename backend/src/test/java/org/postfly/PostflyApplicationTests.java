package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postfly.delivery.DeliveryWorker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@IntegrationTest
class PostflyApplicationTests {

    @Autowired private MockMvcTester mvc;

    @Autowired private Environment environment;

    @Autowired private ApplicationContext context;

    @Autowired private JdbcClient jdbc;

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

    /**
     * A test stores deliveries to destinations that do not exist. With a worker in the application
     * of the tests, each of them would be sent.
     */
    @Test
    void applicationOfTheTestsSendsNoDeliveriesByItself() {
        assertThat(context.getBeansOfType(DeliveryWorker.class)).isEmpty();
    }

    /**
     * With many deliveries waiting, PostgreSQL would compile the statement that takes them off the
     * queue at every call. Compiling it takes many times longer than running it.
     */
    @Test
    void connectionsOfPostflyTurnOffTheJitCompilerOfPostgresql() {
        assertThat(jdbc.sql("SHOW jit").query(String.class).single()).isEqualTo("off");
    }

    /** Flyway creates and changes the tables. Hibernate must never do that. */
    @Test
    void hibernateOnlyChecksThatTheEntitiesFitTheTables() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
    }

    /**
     * Otherwise a database connection would be held for as long as a web request lasts, also while
     * a slow sender is still uploading a webhook.
     */
    @Test
    void databaseSessionIsNotKeptOpenForAWholeWebRequest() {
        assertThat(context.getBeansOfType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
    }

    @Test
    void virtualThreadsAreEnabled() throws Exception {
        assertThat(taskExecutor.submit(() -> Thread.currentThread().isVirtual()).get()).isTrue();
    }
}
