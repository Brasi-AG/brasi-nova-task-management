package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.entity.TaskFirmRelation;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import io.keel.framework.api.scaffold.ScaffoldSchema;
import io.keel.framework.api.scaffold.ScaffoldSchemaConfig;
import io.keel.framework.api.scaffold.ScaffoldType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * Leitplanke read-only (Intake #153, Thema 2, wie bei {@code TaskDivision}): die drei
 * Projektions-Entities tragen nur {@link ScaffoldType#MODEL}, und kein Controller bietet eine
 * schreibende Route auf sie an.
 */
class FirmRelationReadOnlyTest {

  private static final List<Class<?>> ENTITIES =
      List.of(TaskFirmRelation.class, TaskGroupEdge.class, TaskFirmProvider.class);

  private static final List<String> FORBIDDEN_TYPE_NAMES =
      List.of("TaskFirmRelation", "TaskGroupEdge", "TaskFirmProvider");

  private static final List<String> FORBIDDEN_PATH_PARTS =
      List.of("firm-relation", "group-edge", "firm-provider", "verbund", "konzern", "dienstleister");

  private static final List<RequestMethod> WRITE_METHODS =
      List.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE);

  @Test
  @DisplayName("die drei Entities tragen nur ScaffoldType.MODEL")
  void entities_are_model_only() {
    for (final Class<?> entity : ENTITIES) {
      final ScaffoldSchemaConfig config = entity.getAnnotation(ScaffoldSchemaConfig.class);
      assertThat(config).as(entity.getSimpleName()).isNotNull();
      assertThat(Arrays.stream(config.value()).map(ScaffoldSchema::type))
          .as(entity.getSimpleName())
          .containsExactly(ScaffoldType.MODEL);
    }
  }

  @Test
  @DisplayName("kein Controller hat eine schreibende Route auf die Projektion")
  void no_controller_writes_projection() throws ClassNotFoundException {
    final ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
    final List<String> violations = new ArrayList<>();
    int controllers = 0;
    for (final BeanDefinition candidate :
        scanner.findCandidateComponents("de.brasi.nova.taskmanagement")) {
      controllers++;
      final Class<?> type = Class.forName(candidate.getBeanClassName());
      final RequestMapping classMapping =
          AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
      for (final Method method : type.getMethods()) {
        final RequestMapping mapping =
            AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
        if (mapping == null || !isWrite(mapping)) {
          continue;
        }
        final String signature = method.toGenericString();
        final String paths =
            (paths(classMapping) + " " + paths(mapping)).toLowerCase(Locale.ROOT);
        if (FORBIDDEN_TYPE_NAMES.stream().anyMatch(signature::contains)
            || FORBIDDEN_PATH_PARTS.stream().anyMatch(paths::contains)) {
          violations.add(type.getSimpleName() + "#" + method.getName() + " " + paths);
        }
      }
    }
    assertThat(controllers).as("Controller gefunden").isPositive();
    assertThat(violations).isEmpty();
  }

  private static boolean isWrite(final RequestMapping mapping) {
    return mapping.method().length == 0
        || Arrays.stream(mapping.method()).anyMatch(WRITE_METHODS::contains);
  }

  private static String paths(final RequestMapping mapping) {
    if (mapping == null) {
      return "";
    }
    return String.join(" ", mapping.path()) + " " + String.join(" ", mapping.value());
  }
}
