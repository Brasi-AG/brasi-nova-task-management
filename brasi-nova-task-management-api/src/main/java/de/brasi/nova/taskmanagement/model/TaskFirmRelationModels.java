/*
 * Copyright (C) 2026 Keel GmbH. Alle Rechte vorbehalten.
 */
package de.brasi.nova.taskmanagement.model;

import io.keel.framework.api.service.model.PatchValue;
import io.keel.framework.api.service.model.BaseSingleUpdateModel;
import io.keel.framework.api.service.model.query.SearchResponse;

import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.PagedModel;

import io.keel.framework.api.service.model.BaseBatchUpdateModel;
import io.keel.framework.api.service.model.BaseCreateModel;
import io.keel.framework.api.service.model.BaseModel;
import io.keel.framework.api.service.model.BasePatchModel;
import io.keel.framework.api.service.model.BaseUpdateModel;
import io.keel.framework.api.service.model.CreateModel;
import io.keel.framework.api.service.model.InfoModel;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.hateoas.server.core.Relation;

/*
 * Auto-generierte DTOs für die Entität TaskFirmRelation.
 * NICHT MANUELL BEARBEITEN!
 * Diese Datei wird bei jeder Ausführung der CLI überschrieben.
 */


public class TaskFirmRelationModels {

  @Relation(collectionRelation = "taskFirmRelationCollection", itemRelation = "taskFirmRelationModel")
  @Schema(
    name = "TaskFirmRelationModel",
    description = """
# TaskFirmRelationModel

> **Hinweis:** Automatisch erzeugter Platzhalter. Bitte fachlich befüllen
> (Zweck, Felder, Relationen/HATEOAS, Beispiele).
"""
  )
  @Getter
  @Setter
  public static class TaskFirmRelationModel extends BaseModel<TaskFirmRelationModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmRelationCreateModel extends BaseCreateModel implements CreateModel {

  }

  @Deprecated(since = "2.3.0", forRemoval = true)
  @Getter
  @Setter
  public static class TaskFirmRelationUpdateModel extends BaseUpdateModel<TaskFirmRelationUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmRelationSingleUpdateModel extends BaseSingleUpdateModel<TaskFirmRelationSingleUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmRelationBatchUpdateModel extends BaseBatchUpdateModel<TaskFirmRelationBatchUpdateModel> {

  }

  @Getter
  @Setter
  @Schema(name = "TaskFirmRelationPatchModel", description = "Datenmodell für Teil-Aktualisierungen (Patch) einer TaskFirmRelation-Entität. Nur gesetzte Felder werden geändert.")
  public static class TaskFirmRelationPatchModel extends BasePatchModel<TaskFirmRelationPatchModel>{

}

@Relation(collectionRelation = "taskFirmRelationInfoCollection", itemRelation = "taskFirmRelationInfoModel")
@Schema(
  name = "TaskFirmRelationInfoModel",
  description = "Leichtgewichtige Referenz auf TaskFirmRelation."
)
@Getter
@Setter
@NoArgsConstructor
public static class TaskFirmRelationInfoModel extends InfoModel<TaskFirmRelationInfoModel> {

}

  @Schema(
    name = "TaskFirmRelationCollection",
    description = "Sammlung von TaskFirmRelation-Entitäten mit HATEOAS-Links"
  )
  public static class TaskFirmRelationCollection extends CollectionModel<TaskFirmRelationModel> {
  }

  @Schema(
    name = "PagedTaskFirmRelationCollection",
    description = "Paginierte Sammlung von TaskFirmRelation-Entitäten"
  )
  public static class PagedTaskFirmRelationCollection extends PagedModel<TaskFirmRelationModel> {
  }

  @Schema(
    name = "TaskFirmRelationSearchResponse",
    description = "Keyset-paginierte Suchantwort fuer TaskFirmRelation-Ressourcen"
  )
  public static class TaskFirmRelationSearchResponse extends SearchResponse<TaskFirmRelationModel> {
  }

}
