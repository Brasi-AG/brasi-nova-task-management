package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.User;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaId;
import io.keel.framework.api.annotation.db.NovaTenantRoot;
import io.keel.framework.api.enums.IdGenerationStrategy;
import java.lang.reflect.Field;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Prueft den Schreibvertrag der lokalen Stammsaetze ohne Datenbank. */
class MasterDataEntityTest {

  @Test
  void firm_is_a_tenant_root_with_sequence_ids() throws Exception {
    assertThat(Firm.class.isAnnotationPresent(NovaTenantRoot.class)).isTrue();
    assertThat(idField(Firm.class).getAnnotation(NovaId.class).strategy())
        .isEqualTo(IdGenerationStrategy.SEQUENCE);
  }

  @Test
  void user_uses_local_sequence_ids() throws Exception {
    assertThat(idField(User.class).getAnnotation(NovaId.class).strategy())
        .isEqualTo(IdGenerationStrategy.SEQUENCE);
  }

  @Test
  void firm_does_not_map_diamant_tenant_number() {
    assertThat(
            Arrays.stream(Firm.class.getDeclaredFields())
                .map(field -> field.getAnnotation(NovaColumn.class))
                .filter(java.util.Objects::nonNull)
                .map(NovaColumn::name))
        .doesNotContain("DIAMAND_MANDANT_NR");
  }

  private static Field idField(final Class<?> type) throws NoSuchFieldException {
    for (Class<?> current = type; current != null; current = current.getSuperclass()) {
      try {
        return current.getDeclaredField("id");
      } catch (final NoSuchFieldException ignored) {
        // Die geerbte Id ist ebenso Teil des Schreibvertrags.
      }
    }
    throw new NoSuchFieldException("id");
  }
}
