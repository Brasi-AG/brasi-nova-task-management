package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.inbox.model.ArchiveSearchPageSchema;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import de.brasi.nova.taskmanagement.tag.model.GroupTagSchema;
import de.brasi.nova.taskmanagement.tag.model.TagCreateInput;
import de.brasi.nova.taskmanagement.tag.model.TagModel;
import de.brasi.nova.taskmanagement.tag.model.TagUpdateInput;
import de.brasi.nova.taskmanagement.web.TranslatesLockConflicts;
import de.brasi.nova.taskmanagement.web.model.CreatedResourceResponse;
import io.keel.framework.api.security.permission.RequiresPermission;
import io.keel.framework.web.exception.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pflege der Verbund-Tags (Intake #153, Thema 4, Ebene 2): Tags, die der obersten Mutter eines
 * Verbunds gehoeren und in allen Mandanten dieses Verbunds waehlbar sind.
 *
 * <p>Berechtigungen: Jeder Handler traegt {@link RequiresPermission} mit {@link
 * TaskManagementPermissions#GROUP_TAG_ADMIN} (Pflicht fuer Schreib-Endpunkte, arch-v2 §8 und
 * Sentinel AC4). Das Gate prueft nur das Recht im aktiven Mandanten; {@link GroupTagService} prueft
 * zusaetzlich die Verbund-Zugehoerigkeit des Tags ({@link GroupTagPermission}) und maskiert fremde,
 * globale oder geloeschte Tags als 404.
 *
 * <p>Bewusst KEIN {@code @EnableNovaHateoas}: Regel-Owner fuer {@code TaskTag} ist allein der
 * {@link TagController} (Sentinel AC7). Verbund-Tags tragen in diesem Thema keine Pflege-Links; die
 * Liste ist daher wie bei anderen Controllern ohne Regel-Owner ein schlichtes JSON-Array.
 */
@RestController
@TranslatesLockConflicts(message = TranslatesLockConflicts.TAG)
@RequestMapping("/api/v1/group-tags")
public class GroupTagController {

  private static final String DESCRIPTION_400_ID =
      "Ungueltige Anfrage: keine gueltige UUID als Verbund-Tag-Id im Pfad.";
  private static final String DESCRIPTION_401 = "Kein oder ungueltiges JWT.";
  private static final String DESCRIPTION_403 = "Fehlende GROUP_TAG_ADMIN-Berechtigung.";
  private static final String DESCRIPTION_404 =
      "Verbund-Tag nicht gefunden: unbekannt, global, geloescht oder ausserhalb des Verbunds"
          + " (neutral maskiert).";
  private static final String DESCRIPTION_LOCK =
      "Sperrkonflikt der Datenbank durch einen parallelen Schreibzugriff: Meldung „"
          + TranslatesLockConflicts.TAG
          + "“, nichts wurde geaendert, die Anfrage wiederholen.";

  private final GroupTagService groupTagService;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public GroupTagController(final GroupTagService groupTagService) {
    this.groupTagService = groupTagService;
  }

  /**
   * Liefert die Pflegeliste der Verbund-Tags, die im Verbund des aktiven Mandanten sichtbar sind.
   *
   * @return 200 OK mit Liste der Verbund-Tags (auch deaktivierte)
   */
  @Operation(
      summary = "Verbund-Tags auflisten",
      description =
          "Liefert die Verbund-Tags, deren Eigentuemer-Firma mit dem aktiven Mandanten eine"
              + " oberste Mutter teilt, auch deaktivierte (modelState), zur Pflege. Das sind die"
              + " Tags der aktuellen obersten Mutter und die frueherer Eigentuemer, solange sie im"
              + " selben Verbund liegen. Erfordert GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Verbund-Tags erfolgreich geladen.",
        content =
            @Content(
                mediaType = "application/json",
                array = @ArraySchema(schema = @Schema(implementation = GroupTagSchema.Item.class)),
                examples = @ExampleObject(value = GroupTagApiExamples.LIST))),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_LIST)))
  })
  @GetMapping
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<List<TagModel>> listGroupTags() {
    return ResponseEntity.ok(groupTagService.list());
  }

  /**
   * Legt einen Verbund-Tag an; Eigentuemer ist die oberste Mutter des aktiven Mandanten.
   *
   * @param input Eingabe-DTO (name; optional severityCode; optional color)
   * @return 201 Created mit {"id": "<uuid>"}
   */
  @Operation(
      summary = "Verbund-Tag anlegen",
      description =
          "Legt einen Verbund-Tag bei der obersten Mutter des aktiven Mandanten an (name; optional"
              + " color als Hex #RGB/#RRGGBB; optional severityCode). Erfordert"
              + " GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Verbund-Tag erfolgreich angelegt.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = CreatedResourceResponse.class),
                examples = @ExampleObject(value = GroupTagApiExamples.CREATED))),
    @ApiResponse(
        responseCode = "400",
        description =
            "Ungueltige Eingabe: leerer/zu langer Name, ungueltiger Hex-color, oder unbekannter"
                + " bzw. nicht-kanonischer severityCode.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.BAD_REQUEST_NAME_CREATE))),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_CREATE))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Fuer den aktiven Mandanten ist keine oberste Mutter als Eigentuemer ermittelbar,"
                + " oder Sperrkonflikt der Datenbank (Anfrage wiederholen).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "kein-eigentuemer",
                      value = GroupTagApiExamples.CONFLICT_NO_OWNER),
                  @ExampleObject(
                      name = "sperrkonflikt",
                      value = GroupTagApiExamples.CONFLICT_LOCK_CREATE)
                }))
  })
  @PostMapping
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<Map<String, UUID>> createGroupTag(
      @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description = "Daten des neuen Verbund-Tags.",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = TagCreateInput.class),
                      examples = @ExampleObject(value = GroupTagApiExamples.CREATE_REQUEST)))
          @RequestBody
          final TagCreateInput input) {
    final UUID id = groupTagService.create(input);
    return ResponseEntity.created(URI.create("/api/v1/group-tags/" + id)).body(Map.of("id", id));
  }

  /**
   * Aktualisiert einen Verbund-Tag (PatchValue-Semantik wie beim globalen Katalog).
   *
   * @param id externe UUID des Verbund-Tags
   * @param input Patch-Eingabe (name, severityCode, color - je optional/PatchValue)
   * @return 204 No Content
   */
  @Operation(
      summary = "Verbund-Tag aktualisieren",
      description =
          "Aktualisiert einen Verbund-Tag (name, severityCode und/oder color; PatchValue: absent ="
              + " unveraendert, color null/leer = Farbe und severity loeschen). Erfordert"
              + " GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Verbund-Tag erfolgreich aktualisiert."),
    @ApiResponse(
        responseCode = "400",
        description =
            "Ungueltige Eingabe: leerer/zu langer Name, ungueltiger Hex-color, unbekannter bzw."
                + " nicht-kanonischer severityCode, oder widerspruechliche color-Loeschung +"
                + " severityCode-Setzen, oder keine gueltige UUID als Verbund-Tag-Id im Pfad.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "leerer-name",
                      value = GroupTagApiExamples.BAD_REQUEST_NAME_UPDATE),
                  @ExampleObject(
                      name = "keine-uuid",
                      value = GroupTagApiExamples.BAD_REQUEST_ID_UPDATE)
                })),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_UPDATE))),
    @ApiResponse(
        responseCode = "404",
        description = DESCRIPTION_404,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.NOT_FOUND_UPDATE))),
    @ApiResponse(
        responseCode = "409",
        description = DESCRIPTION_LOCK,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.CONFLICT_LOCK_UPDATE)))
  })
  @PutMapping("/{id}")
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<Void> updateGroupTag(
      @Parameter(description = "Externe UUID des Verbund-Tags.", required = true) @PathVariable
          final UUID id,
      @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description = "Zu aendernde Felder des Verbund-Tags (nicht genannte bleiben).",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = TagUpdateInput.class),
                      examples = @ExampleObject(value = GroupTagApiExamples.UPDATE_REQUEST)))
          @RequestBody
          final TagUpdateInput input) {
    groupTagService.update(id, input);
    return ResponseEntity.noContent().build();
  }

  /**
   * Deaktiviert einen Verbund-Tag; bestehende Zuordnungen bleiben erhalten.
   *
   * @param id externe UUID des Verbund-Tags
   * @return 204 No Content
   */
  @Operation(
      summary = "Verbund-Tag deaktivieren",
      description =
          "Deaktiviert einen Verbund-Tag (ENTITY_STATUS=DEACTIVE). Bestehende Zuordnungen bleiben;"
              + " der Tag ist nicht mehr neu auswaehlbar und laesst sich wieder aktivieren."
              + " Erfordert GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Verbund-Tag erfolgreich deaktiviert."),
    @ApiResponse(
        responseCode = "400",
        description = DESCRIPTION_400_ID,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.BAD_REQUEST_ID_DEACTIVATE))),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_DEACTIVATE))),
    @ApiResponse(
        responseCode = "404",
        description = DESCRIPTION_404,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.NOT_FOUND_DEACTIVATE))),
    @ApiResponse(
        responseCode = "409",
        description = DESCRIPTION_LOCK,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.CONFLICT_LOCK_DEACTIVATE)))
  })
  @PostMapping("/{id}/deactivate")
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<Void> deactivateGroupTag(
      @Parameter(description = "Externe UUID des Verbund-Tags.", required = true) @PathVariable
          final UUID id) {
    groupTagService.deactivate(id);
    return ResponseEntity.noContent().build();
  }

  /**
   * Aktiviert einen deaktivierten Verbund-Tag wieder.
   *
   * @param id externe UUID des Verbund-Tags
   * @return 204 No Content
   */
  @Operation(
      summary = "Verbund-Tag aktivieren",
      description =
          "Aktiviert einen deaktivierten Verbund-Tag wieder (ENTITY_STATUS=ACTIVE); er ist danach"
              + " wieder auswaehlbar. Erfordert GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Verbund-Tag erfolgreich aktiviert."),
    @ApiResponse(
        responseCode = "400",
        description = DESCRIPTION_400_ID,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.BAD_REQUEST_ID_ACTIVATE))),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_ACTIVATE))),
    @ApiResponse(
        responseCode = "404",
        description = DESCRIPTION_404,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.NOT_FOUND_ACTIVATE))),
    @ApiResponse(
        responseCode = "409",
        description = DESCRIPTION_LOCK,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.CONFLICT_LOCK_ACTIVATE)))
  })
  @PostMapping("/{id}/activate")
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<Void> activateGroupTag(
      @Parameter(description = "Externe UUID des Verbund-Tags.", required = true) @PathVariable
          final UUID id) {
    groupTagService.activate(id);
    return ResponseEntity.noContent().build();
  }

  /**
   * Loescht einen Verbund-Tag fail-closed: nur wenn er an keine Aufgabe mehr referenziert ist.
   *
   * @param id externe UUID des Verbund-Tags
   * @return 204 No Content
   */
  @Operation(
      summary = "Verbund-Tag loeschen (fail-closed)",
      description =
          "Loescht einen Verbund-Tag, aber NUR wenn er an keine Aufgabe mehr referenziert ist. Ist"
              + " er noch referenziert, wird mit 409 abgelehnt (Tag bleibt unveraendert); die"
              + " Meldung nennt die Anzahl referenzierender Aufgaben. Erfordert"
              + " GROUP_TAG_ADMIN-Berechtigung.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Verbund-Tag erfolgreich geloescht."),
    @ApiResponse(
        responseCode = "400",
        description = DESCRIPTION_400_ID,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.BAD_REQUEST_ID_DELETE))),
    @ApiResponse(
        responseCode = "401",
        description = DESCRIPTION_401,
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = GroupTagApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = DESCRIPTION_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.FORBIDDEN_DELETE))),
    @ApiResponse(
        responseCode = "404",
        description = DESCRIPTION_404,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = GroupTagApiExamples.NOT_FOUND_DELETE))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Verbund-Tag ist noch an mindestens eine Aufgabe referenziert (Anzahl in der"
                + " Meldung), oder Sperrkonflikt der Datenbank (Anfrage wiederholen).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "noch-referenziert",
                      value = GroupTagApiExamples.CONFLICT_REFERENCED),
                  @ExampleObject(
                      name = "sperrkonflikt",
                      value = GroupTagApiExamples.CONFLICT_LOCK_DELETE)
                }))
  })
  @DeleteMapping("/{id}")
  @RequiresPermission(TaskManagementPermissions.GROUP_TAG_ADMIN)
  public ResponseEntity<Void> deleteGroupTag(
      @Parameter(description = "Externe UUID des Verbund-Tags.", required = true) @PathVariable
          final UUID id) {
    groupTagService.delete(id);
    return ResponseEntity.noContent().build();
  }
}
