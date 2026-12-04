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
 * Auto-generierte DTOs für die Entität TaskFirmProvider.
 * NICHT MANUELL BEARBEITEN!
 * Diese Datei wird bei jeder Ausführung der CLI überschrieben.
 */


public class TaskFirmProviderModels {

  @Relation(collectionRelation = "taskFirmProviderCollection", itemRelation = "taskFirmProviderModel")
  @Schema(
    name = "TaskFirmProviderModel",
    description = """
# TaskFirmProviderModel

> **Hinweis:** Automatisch erzeugter Platzhalter. Bitte fachlich befüllen
> (Zweck, Felder, Relationen/HATEOAS, Beispiele).
"""
  )
  @Getter
  @Setter
  public static class TaskFirmProviderModel extends BaseModel<TaskFirmProviderModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmProviderCreateModel extends BaseCreateModel implements CreateModel {

  }

  @Deprecated(since = "2.3.0", forRemoval = true)
  @Getter
  @Setter
  public static class TaskFirmProviderUpdateModel extends BaseUpdateModel<TaskFirmProviderUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmProviderSingleUpdateModel extends BaseSingleUpdateModel<TaskFirmProviderSingleUpdateModel> {

  }

  @Getter
  @Setter
  public static class TaskFirmProviderBatchUpdateModel extends BaseBatchUpdateModel<TaskFirmProviderBatchUpdateModel> {

  }

  @Getter
  @Setter
  @Schema(name = "TaskFirmProviderPatchModel", description = "Datenmodell für Teil-Aktualisierungen (Patch) einer TaskFirmProvider-Entität. Nur gesetzte Felder werden geändert.")
  public static class TaskFirmProviderPatchModel extends BasePatchModel<TaskFirmProviderPatchModel>{

}

@Relation(collectionRelation = "taskFirmProviderInfoCollection", itemRelation = "taskFirmProviderInfoModel")
@Schema(
  name = "TaskFirmProviderInfoModel",
  description = "Leichtgewichtige Referenz auf TaskFirmProvider."
)
@Getter
@Setter
@NoArgsConstructor
public static class TaskFirmProviderInfoModel extends InfoModel<TaskFirmProviderInfoModel> {

}

  @Schema(
    name = "TaskFirmProviderCollection",
    description = "Sammlung von TaskFirmProvider-Entitäten mit HATEOAS-Links"
  )
  public static class TaskFirmProviderCollection extends CollectionModel<TaskFirmProviderModel> {
  }

  @Schema(
    name = "PagedTaskFirmProviderCollection",
    description = "Paginierte Sammlung von TaskFirmProvider-Entitäten"
  )
  public static class PagedTaskFirmProviderCollection extends PagedModel<TaskFirmProviderModel> {
  }

  @Schema(
    name = "TaskFirmProviderSearchResponse",
    description = "Keyset-paginierte Suchantwort fuer TaskFirmProvider-Ressourcen"
  )
  public static class TaskFirmProviderSearchResponse extends SearchResponse<TaskFirmProviderModel> {
  }

}
