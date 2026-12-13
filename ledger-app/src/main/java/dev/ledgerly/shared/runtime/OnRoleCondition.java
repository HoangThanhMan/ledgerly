package dev.ledgerly.shared.runtime;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when the instance runs the role named by {@link RunsIn}. */
class OnRoleCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        AppRole role = metadata.getAnnotations().get(RunsIn.class).getEnum("value", AppRole.class);
        return AppRole.of(context.getEnvironment()).contains(role);
    }
}
