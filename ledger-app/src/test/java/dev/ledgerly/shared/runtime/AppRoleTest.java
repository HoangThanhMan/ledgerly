package dev.ledgerly.shared.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class AppRoleTest {

    @Test
    void readsEachRoleWhateverTheCaseAndSpacing() {
        assertThat(AppRole.parse(List.of("api"))).containsExactly(AppRole.API);
        assertThat(AppRole.parse(List.of(" Worker "))).containsExactly(AppRole.WORKER);
        assertThat(AppRole.parse(List.of("api", "worker"))).isEqualTo(EnumSet.allOf(AppRole.class));
    }

    @Test
    void refusesAnUnknownRole() {
        assertThatThrownBy(() -> AppRole.parse(List.of("api", "wroker")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("wroker")
                .hasMessageContaining("api, worker");
    }

    @Test
    void refusesNoRoleAtAll() {
        assertThatThrownBy(() -> AppRole.parse(List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledgerly.roles");
        assertThatThrownBy(() -> AppRole.parse(List.of(" "))).isInstanceOf(IllegalArgumentException.class);
    }
}
