package dev.ledgerly;

import java.util.Arrays;
import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.web.bind.annotation.RestController;

/** What a running context does, by role: which of Ledgerly's controllers, Kafka listeners and scheduled tasks exist. */
final class RoleBeans {

    private RoleBeans() {}

    static List<String> controllers(ApplicationContext context) {
        return context.getBeansWithAnnotation(RestController.class).values().stream()
                .map(bean -> bean.getClass().getName())
                .filter(name -> name.startsWith("dev.ledgerly."))
                .map(name -> name.substring(name.lastIndexOf('.') + 1).replaceAll("\\$\\$.*", ""))
                .sorted()
                .toList();
    }

    static int kafkaListeners(ApplicationContext context) {
        return context.getBeansOfType(KafkaListenerEndpointRegistry.class).values().stream()
                .mapToInt(registry -> registry.getListenerContainerIds().size())
                .sum();
    }

    static List<String> scheduledTasks(ApplicationContext context) {
        return context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(task -> task.getTask().toString())
                .map(description -> Arrays.stream(description.split("\\."))
                        .skip(Math.max(0, description.split("\\.").length - 2))
                        .reduce((a, b) -> a + "." + b)
                        .orElse(description))
                .sorted()
                .toList();
    }
}
