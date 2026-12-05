package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.brasi.nova.taskmanagement.tag.model.GroupTagSchema;
import de.brasi.nova.taskmanagement.tag.model.TagModel;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Haelt das Doku-Schema der Verbund-Tag-Pflegeliste ({@link GroupTagSchema}) deckungsgleich mit der
 * Wire-Form von {@link TagModel} und mit dem Listenbeispiel {@link GroupTagApiExamples#LIST}: kommt
 * ein Feld hinzu oder faellt eines weg, muss die OpenAPI-Beschreibung nachgezogen werden.
 */
class GroupTagSchemaTest {

  /** Von BaseModel geerbte Wire-Felder der Liste (ohne {@code _links}, {@code createdAt}). */
  private static final Set<String> INHERITED_WIRE_FIELDS = Set.of("id", "modelState");

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  @DisplayName("item_schema_hat_genau_die_wire_felder_von_tag_model")
  void item_schema_hat_genau_die_wire_felder_von_tag_model() {
    final Set<String> wire = new HashSet<>(INHERITED_WIRE_FIELDS);
    for (final Field field : TagModel.class.getDeclaredFields()) {
      final JsonProperty property = field.getAnnotation(JsonProperty.class);
      if (property != null) {
        wire.add(property.value());
      }
    }
    assertThat(componentNames(GroupTagSchema.Item.class)).containsExactlyInAnyOrderElementsOf(wire);
  }

  @Test
  @DisplayName("listenbeispiel_traegt_genau_die_felder_des_schemas")
  void listenbeispiel_traegt_genau_die_felder_des_schemas() throws Exception {
    final JsonNode list = MAPPER.readTree(GroupTagApiExamples.LIST);
    assertThat(list.isArray()).as("Beispiel ist ein Array").isTrue();
    assertThat(list.size()).as("Beispiel hat Eintraege").isPositive();
    for (final JsonNode item : list) {
      assertThat(fieldNames(item))
          .containsExactlyInAnyOrderElementsOf(componentNames(GroupTagSchema.Item.class));
      assertThat(item.get("modelState").isObject()).as("modelState ist ein Objekt").isTrue();
      assertThat(fieldNames(item.get("modelState")))
          .containsExactlyInAnyOrderElementsOf(componentNames(GroupTagSchema.State.class));
    }
  }

  private static List<String> componentNames(final Class<? extends Record> type) {
    final List<String> names = new ArrayList<>();
    for (final RecordComponent component : type.getRecordComponents()) {
      names.add(component.getName());
    }
    return names;
  }

  private static List<String> fieldNames(final JsonNode node) {
    final List<String> names = new ArrayList<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }
}
