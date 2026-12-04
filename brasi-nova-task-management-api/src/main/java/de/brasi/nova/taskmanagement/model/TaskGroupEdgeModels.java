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
 * Auto-generierte DTOs für die Entität TaskGroupEdge.
 * NICHT MANUELL BEARBEITEN!
 * Diese Datei wird bei jeder Ausführung der CLI überschrieben.
 */


public class TaskGroupEdgeModels {

  @Relation(collectionRelation = "taskGroupEdgeCollection", itemRelation = "taskGroupEdgeModel")
  @Schema(
    name = "TaskGroupEdgeModel",
    description = """
# TaskGroupEdgeModel

> **Hinweis:** Automatisch erzeugter Platzhalter. Bitte fachlich befüllen
> (Zweck, Felder, Relationen/HATEOAS, Beispiele).
"""
  )
  @Getter
  @Setter
  public static class TaskGroupEdgeModel extends BaseModel<TaskGroupEdgeModel> {

  }

  @Getter
  @Setter
  public static class TaskGroupEdgeCreateModel extends BaseCreateModel implements CreateModel {

  }

  @Deprecated(since = "2.3.0", forRemoval = true)
  @Getter
  @Setter
  public static class TaskGroupEdgeUpdateModel extends BaseUpdateModel<TaskGroupEdgeUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskGroupEdgeSingleUpdateModel extends BaseSingleUpdateModel<TaskGroupEdgeSingleUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskGroupEdgeBatchUpdateModel extends BaseBatchUpdateModel<TaskGroupEdgeBatchUpdateModel> {

  }

  @Getter
  @Setter
  @Schema(name = "TaskGroupEdgePatchModel", description = "Datenmodell für Teil-Aktualisierungen (Patch) einer TaskGroupEdge-Entität. Nur gesetzte Felder werden geändert.")
  public static class TaskGroupEdgePatchModel extends BasePatchModel<TaskGroupEdgePatchModel>{

}

@Relation(collectionRelation = "taskGroupEdgeInfoCollection", itemRelation = "taskGroupEdgeInfoModel")
@Schema(
  name = "TaskGroupEdgeInfoModel",
  description = "Leichtgewichtige Referenz auf TaskGroupEdge."
)
@Getter
@Setter
@NoArgsConstructor
public static class TaskGroupEdgeInfoModel extends InfoModel<TaskGroupEdgeInfoModel> {

}

  @Schema(
    name = "TaskGroupEdgeCollection",
    description = "Sammlung von TaskGroupEdge-Entitäten mit HATEOAS-Links"
  )
  public static class TaskGroupEdgeCollection extends CollectionModel<TaskGroupEdgeModel> {
  }

  @Schema(
    name = "PagedTaskGroupEdgeCollection",
    description = "Paginierte Sammlung von TaskGroupEdge-Entitäten"
  )
  public static class PagedTaskGroupEdgeCollection extends PagedModel<TaskGroupEdgeModel> {
  }

  @Schema(
    name = "TaskGroupEdgeSearchResponse",
    description = "Keyset-paginierte Suchantwort fuer TaskGroupEdge-Ressourcen"
  )
  public static class TaskGroupEdgeSearchResponse extends SearchResponse<TaskGroupEdgeModel> {
  }

}
