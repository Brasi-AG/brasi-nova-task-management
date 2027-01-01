package de.brasi.nova.taskmanagement.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Test fuer {@link TaskKeysetSql}: die MSSQL-Variante ({@link TaskKeysetSql.Ms}) muss bis auf
 * die Schema-Praefixe textgleich mit der Standard-Variante ({@link TaskKeysetSql.Std}) sein, und
 * jede Abfrage-Konstante muss den Mandanten ueber {@code :tenantId} binden (Intake #153, Thema 5
 * Teil 2).
 */
class TaskKeysetSqlTest {

  /** Die acht Abfragen, die {@link TaskKeysetQueryRepository} per {@code @NovaQuery} nutzt. */
  private static final List<String> QUERIES =
      List.of(
          "ACTIVE_PAGE",
          "DONE_PAGE",
          "LEFT_PAGE",
          "ALL_PAGE",
          "SEARCH_PAGE",
          "COUNT_ALL",
          "COUNT_DONE",
          "COUNT_LEFT");

  @Test
  @DisplayName("ms_und_std_haben_dieselben_konstanten")
  void ms_und_std_haben_dieselben_konstanten() throws IllegalAccessException {
    assertThat(constants(TaskKeysetSql.Ms.class).keySet())
        .containsExactlyElementsOf(constants(TaskKeysetSql.Std.class).keySet());
  }

  @Test
  @DisplayName("ms_ist_nach_entfernen_der_schema_praefixe_textgleich_mit_std")
  void ms_ist_nach_entfernen_der_schema_praefixe_textgleich_mit_std()
      throws IllegalAccessException {
    final Map<String, String> std = constants(TaskKeysetSql.Std.class);
    final Map<String, String> ms = constants(TaskKeysetSql.Ms.class);
    assertThat(std).isNotEmpty();
    for (final Map.Entry<String, String> entry : std.entrySet()) {
      final String name = entry.getKey();
      assertThat(stripSchema(ms.get(name))).as("Konstante %s", name).isEqualTo(entry.getValue());
    }
  }

  @Test
  @DisplayName("jede_abfrage_konstante_bindet_tenant_id")
  void jede_abfrage_konstante_bindet_tenant_id() throws IllegalAccessException {
    final Map<String, String> std = constants(TaskKeysetSql.Std.class);
    final Map<String, String> ms = constants(TaskKeysetSql.Ms.class);
    for (final String name : QUERIES) {
      assertThat(std.get(name)).as("Std.%s", name).contains(":tenantId");
      assertThat(ms.get(name)).as("Ms.%s", name).contains(":tenantId");
    }
  }

  /**
   * Beide Suchzweige filtern Zeilen mit der UUID des Anfragers aus fremden Firmen heraus (Paritaet
   * mit {@code InboxSnapshotService#addForeignRows}); vorher fehlte das Praedikat im fremden Zweig.
   */
  @Test
  @DisplayName("eigener_und_fremder_suchzweig_tragen_den_anfrager_filter")
  void eigener_und_fremder_suchzweig_tragen_den_anfrager_filter() throws IllegalAccessException {
    final String filter =
        " AND (sp.PARTICIPANT_REF <> :userRef OR sp.PARTICIPANT_TENANT_ID = :tenantId)";
    final Map<String, String> std = constants(TaskKeysetSql.Std.class);
    final Map<String, String> ms = constants(TaskKeysetSql.Ms.class);
    for (final String name : List.of("OWN_MATCH", "FOREIGN_MATCH")) {
      assertThat(std.get(name)).as("Std.%s", name).contains(filter);
      assertThat(ms.get(name)).as("Ms.%s", name).contains(filter);
    }
    assertThat(std.get("SEARCH_PAGE").split(Pattern.quote(filter), -1))
        .as("Std.SEARCH_PAGE: Filter in beiden Zweigen")
        .hasSize(3);
  }

  /** Der Firmenbezug der Beteiligung schraenkt den Stammnamen nicht ein. */
  @Test
  void archive_names_use_the_unique_person_row_inside_the_task_participant_scope()
      throws IllegalAccessException {
    for (final var type : List.of(TaskKeysetSql.Std.class, TaskKeysetSql.Ms.class)) {
      for (final String name : List.of("OWN_MATCH", "FOREIGN_MATCH")) {
        assertThat(constants(type).get(name))
            .contains("b.EXTERNALID = sp.PARTICIPANT_REF", "sp.TASK_ID = t.ID")
            .doesNotContain("b.TENANT_ID = sp.PARTICIPANT_TENANT_ID");
      }
    }
  }

  /** Ersetzt {@code [dbo].[NAME]} durch {@code NAME}. */
  private static String stripSchema(final String sql) {
    return sql == null ? null : sql.replaceAll("\\[dbo\\]\\.\\[(\\w+)\\]", "$1");
  }

  /** Liest alle statischen String-Konstanten einer Bausteinklasse, sortiert nach Namen. */
  private static Map<String, String> constants(final Class<?> type) throws IllegalAccessException {
    final Map<String, String> result = new TreeMap<>();
    for (final Field field : type.getDeclaredFields()) {
      final int mod = field.getModifiers();
      if (Modifier.isStatic(mod) && Modifier.isFinal(mod) && field.getType() == String.class) {
        result.put(field.getName(), (String) field.get(null));
      }
    }
    return result;
  }
}
