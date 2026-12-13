package dev.ledgerly.shared.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.Test;

class ApplicationLoginTest {

    private final Context context = mock(Context.class);

    @Test
    void runsAfterEveryMigrationOnly() {
        ApplicationLogin login = new ApplicationLogin("ledgerly_app", "secret");

        assertThat(login.supports(Event.AFTER_MIGRATE, context)).isTrue();
        assertThat(login.supports(Event.BEFORE_MIGRATE, context)).isFalse();
        assertThat(login.supports(Event.AFTER_EACH_MIGRATE, context)).isFalse();
    }

    /** Logging in as the owner would let every query see every merchant's rows. */
    @Test
    void refusesToStartWhenTheApplicationWouldLogInAsAnotherRole() {
        ApplicationLogin login = new ApplicationLogin("ledgerly", "secret");

        assertThatThrownBy(() -> login.handle(Event.AFTER_MIGRATE, context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be ledgerly_app");
        verifyNoInteractions(context);
    }

    @Test
    void refusesAnEmptyPassword() {
        ApplicationLogin login = new ApplicationLogin("ledgerly_app", " ");

        assertThatThrownBy(() -> login.handle(Event.AFTER_MIGRATE, context))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("password is empty");
        verifyNoInteractions(context);
    }
}
