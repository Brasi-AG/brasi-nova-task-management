package de.brasi.nova.taskmanagement.task;

import static org.assertj.core.api.Assertions.assertThat;

import io.keel.framework.api.hateoas.annotation.LinkRule;
import io.keel.framework.api.hateoas.annotation.LinkRules;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Prueft ohne Spring-Kontext die Bedingung der Marker-Links am {@link TaskFacadeController} (Intake
 * #153, Thema 5 Teil 2): pin, flag und mute haengen an {@link TaskHateoas.Specs#IS_WRITE_MEMBER}.
 * Fuer Aufgaben im Kontext-Mandanten liefert die Spec die Schreibmitgliedschaft, fuer fremde
 * Aufgaben {@code isForeignWriteMember} (ACTIVE true, ENDED false). Marker liegen im Mandanten der
 * Person, fremde Teilnehmer duerfen sie also setzen.
 */
class MarkerLinkRuleConditionTest {

  @Test
  void i153_marker_rels_require_write_member_only() {
    final Map<String, List<String>> conditions = conditionsByRel();

    assertThat(conditions)
        .containsEntry(TaskHateoas.Rels.PIN, List.of(TaskHateoas.Specs.IS_WRITE_MEMBER))
        .containsEntry(TaskHateoas.Rels.FLAG, List.of(TaskHateoas.Specs.IS_WRITE_MEMBER))
        .containsEntry(TaskHateoas.Rels.MUTE, List.of(TaskHateoas.Specs.IS_WRITE_MEMBER));
  }

  private static Map<String, List<String>> conditionsByRel() {
    final LinkRules rules = TaskFacadeController.class.getAnnotation(LinkRules.class);
    assertThat(rules).isNotNull();
    return Arrays.stream(rules.value())
        .collect(Collectors.toMap(LinkRule::rel, rule -> List.of(rule.conditions())));
  }
}
