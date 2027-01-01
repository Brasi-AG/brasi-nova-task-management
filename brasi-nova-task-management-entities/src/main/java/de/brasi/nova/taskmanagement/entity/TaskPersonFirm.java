package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.entity.query.QTaskPersonFirm;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaQClass;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Lesende Identity-Projektion einer Person in einer Firma; enthaelt keine Rechte. */
@NovaTable(name = "TASK_PERSON_FIRMA")
@NovaQClass(QTaskPersonFirm.class)
@Getter
@Setter
@NoArgsConstructor
public class TaskPersonFirm extends NovaEntity<TaskPersonFirm> {
  private static final long serialVersionUID = 1L;

  @NovaColumn(name = "PERSON_REF", nullable = false)
  private UUID personRef;

  @NovaColumn(name = "ABGERUFEN_AM", nullable = false)
  private LocalDateTime fetchedAt;
}
