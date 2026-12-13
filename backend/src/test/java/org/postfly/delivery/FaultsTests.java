package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;

class FaultsTests {

    @Test
    void faultWithAnSqlErrorBehindItIsOfTheDatabase() {
        Throwable fault =
                new IllegalStateException(
                        "wrapped", new RuntimeException(new SQLException("no", "08006")));

        assertThat(Faults.isOfTheDatabase(fault)).isTrue();
    }

    @Test
    void springsAndJpasDatabaseFaultsAreOfTheDatabase() {
        assertThat(Faults.isOfTheDatabase(new DataIntegrityViolationException("no"))).isTrue();
        assertThat(Faults.isOfTheDatabase(new CannotCreateTransactionException("no"))).isTrue();
        assertThat(Faults.isOfTheDatabase(new PersistenceException("no"))).isTrue();
        assertThat(Faults.isOfTheDatabase(new SQLException("no"))).isTrue();
    }

    @Test
    void otherFaultsAreNotOfTheDatabase() {
        assertThat(Faults.isOfTheDatabase(new IllegalStateException("no"))).isFalse();
        assertThat(Faults.isOfTheDatabase(new RuntimeException(new NullPointerException())))
                .isFalse();
    }

    @Test
    void kindIsTheClassAndTheSqlStateWithoutTheWordsOfTheDatabase() {
        Throwable fault =
                new DataIntegrityViolationException(
                        "could not execute statement [Failing row contains (secret)]",
                        new SQLException("Failing row contains (secret)", "23514"));

        assertThat(Faults.kind(fault))
                .isEqualTo("DataIntegrityViolationException, SQL state 23514");
    }

    @Test
    void kindIsTheClassAloneWhenThereIsNoSqlState() {
        assertThat(Faults.kind(new CannotCreateTransactionException("secret")))
                .isEqualTo("CannotCreateTransactionException");
        assertThat(Faults.kind(new PersistenceException(new SQLException("secret"))))
                .isEqualTo("PersistenceException");
    }

    @Test
    void sqlStateIsTakenFromTheFirstErrorThatHasOne() {
        Throwable fault =
                new PersistenceException(
                        new SQLException("outer", null, new SQLException("inner", "40001")));

        assertThat(Faults.kind(fault)).isEqualTo("PersistenceException, SQL state 40001");
    }
}
