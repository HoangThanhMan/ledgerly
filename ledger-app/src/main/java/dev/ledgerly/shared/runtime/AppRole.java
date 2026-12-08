package dev.ledgerly.shared.runtime;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/** What an instance does. */
public enum AppRole {
    /** Serves the REST API and its documentation. */
    API,
    /** Publishes the outbox, consumes events and runs the scheduled jobs. */
    WORKER;

    /** The property that lists an instance's roles, comma-separated. */
    public static final String PROPERTY = "ledgerly.roles";

    private static final List<String> DEFAULT = List.of("api", "worker");

    /** The roles {@code environment} asks for; both when it names none. */
    public static Set<AppRole> of(Environment environment) {
        return parse(Binder.get(environment)
                .bind(PROPERTY, Bindable.listOf(String.class))
                .orElse(DEFAULT));
    }

    /**
     * Reads role names, ignoring case and surrounding spaces.
     *
     * @throws IllegalArgumentException if a name is not a role, or there is none
     */
    static Set<AppRole> parse(List<String> names) {
        Set<AppRole> roles = EnumSet.noneOf(AppRole.class);
        for (String name : names) {
            String trimmed = name.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            roles.add(Arrays.stream(values())
                    .filter(role -> role.name().equalsIgnoreCase(trimmed))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Unknown role '%s' in %s; the roles are %s".formatted(trimmed, PROPERTY, known()))));
        }
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("%s names no role; the roles are %s".formatted(PROPERTY, known()));
        }
        return roles;
    }

    private static String known() {
        return Arrays.stream(values())
                .map(role -> role.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(", "));
    }
}
