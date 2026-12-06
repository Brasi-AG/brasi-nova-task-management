package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.inbox.model.ArchiveSearchPageSchema;
import de.brasi.nova.taskmanagement.participant.model.ParticipantFirmSummary;
import de.brasi.nova.taskmanagement.participant.model.ParticipantPage;
import de.brasi.nova.taskmanagement.security.CurrentActor;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.api.security.permission.RequiresPermission;
import io.keel.framework.api.security.user.UserAccessor;
import io.keel.framework.web.exception.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Handgeschriebener Facade-Controller fuer die Teilnehmer-Suche (arch-v2 §7).
 *
 * <p>Route: {@code GET /api/v1/tasks/participants} — fester Pfad, kein Pfad-Parameter. Spring
 * ordnet konkreten Pfad ({@code participants}) STETS vor dem variablen Pfad ({@code {id}} in {@link
 * de.brasi.nova.taskmanagement.task.TaskFacadeController}) ein.
 *
 * <p>Tenant-Kontext: wird vom KSF-Filter aus dem JWT gesetzt; kein {@code runWithTenant} noetig.
 */
@RestController
@RequestMapping("/api/v1/tasks")
public class ParticipantSearchController {

  private final ParticipantSearchService searchService;
  private final ParticipantFirmService firmService;
  private final UserAccessor userAccessor;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public ParticipantSearchController(
      final ParticipantSearchService searchService,
      final ParticipantFirmService firmService,
      final UserAccessor userAccessor) {
    this.searchService = searchService;
    this.firmService = firmService;
    this.userAccessor = userAccessor;
  }

  /**
   * Sucht nach aktiven Benutzern des aktuellen Mandanten als Teilnehmer-Kandidaten.
   *
   * <p>Route {@code /api/v1/tasks/participants} wird NICHT als {@code {id}=participants} gefangen —
   * Spring bevorzugt den konkreten Pfad (Routing-Beweis per IT).
   *
   * @param q Suchbegriff (null/blank = kein Filter)
   * @param cursor opaker Keyset-Cursor (null = erste Seite)
   * @param limit Seitengroesse (default 50, geclampt [1, 100])
   * @param firmId optionale UUID einer zulaessigen fremden Firma (Intake #153); null = eigener
   *     Mandant
   * @return 200 OK mit {@link ParticipantPage}
   */
  @Operation(
      summary = "Teilnehmer-Kandidaten suchen",
      description =
          """
          Liefert die AKTIVEN BENUTZER (mit Benutzerkonto) als Kandidaten fuer Zuweisung \
          (assignees), Beteiligte (participants), Uebergabe und Erwaehnungen (mentions). \
          Mitarbeiter-Stammdaten ohne Benutzerkonto werden nicht geliefert.

          Ohne firmId: die Benutzer des EIGENEN MANDANTEN (Mandant aus dem JWT). Mit firmId: die \
          Benutzer einer zulaessigen fremden Firma aus GET /api/v1/tasks/participant-firms; nur \
          diese Firmen sind erlaubt, sonst 400. Jeder Eintrag traegt die firmId seiner Firma. \
          Benutzer einer fremden Firma werden beim Aufnehmen mit Firmenangabe uebergeben: \
          participantFirms (POST /api/v1/tasks/{id}/participants) bzw. assigneeFirms, jeweils \
          userRef auf firmId.

          Verbindlich: Fuer diese Schreibaufrufe ist die `userRef` aus dieser Antwort zu \
          verwenden. Unbekannte, inaktive oder mandantenfremde userRefs werden dort abgelehnt \
          (in der Regel 400; bei Uebergabe durch Nicht-Mitglieder ohne TASK_WRITE ggf. 403). \
          Ausnahme sind mentions: Sie benachrichtigen aktive Mitglieder der Aufgabe; andere \
          aktive Benutzer aus dieser Liste werden mit TASK_WRITE als Beteiligte aufgenommen, \
          sonst still verworfen. Unbekannte, inaktive oder mandantenfremde userRefs in mentions \
          sind kein Fehler und werden still verworfen; nur fremde Teilnehmer der Aufgabe mit \
          Schreibrecht erhalten die MENTION in ihrer Firma (sie werden nie aufgenommen).

          Ohne q (oder bei leerem q bzw. nur Leerzeichen) werden ALLE aktiven Benutzer des \
          Mandanten geliefert (seitenweise, siehe limit/cursor). q ist ein reiner \
          Teiltreffer-Suchfilter, kein Kontext-Parameter und kein exakter Lookup.

          Die Reihenfolge ist stabil (technisch nach userRef in GUID-Sortierung, fachlich \
          bedeutungslos), aber NICHT alphabetisch. Das Frontend sortiert fuer die Anzeige selbst \
          (z.B. nach fullName).""")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description =
            "Seite mit Teilnehmer-Kandidaten: aktive Benutzer des eigenen Mandanten, mit firmId"
                + " die einer zulaessigen fremden Firma; jeder Eintrag mit firmId.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ParticipantPage.class),
                examples = {
                  @ExampleObject(
                      name = "alle-kandidaten",
                      summary = "Ohne q: alle aktiven Benutzer des Mandanten (letzte Seite)",
                      value =
                          """
                          {"items": [\
                          {"userRef": "550e8400-e29b-41d4-a716-446655440000",\
                           "loginName": "max.mustermann@example.com",\
                           "fullName": "Max Mustermann",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"},\
                          {"userRef": "660e8400-e29b-41d4-a716-446655440001",\
                           "loginName": "erika.musterfrau@example.com",\
                           "fullName": "Erika Musterfrau",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"},\
                          {"userRef": "770e8400-e29b-41d4-a716-446655440002",\
                           "loginName": "hans.beispiel@example.com",\
                           "fullName": "Hans Beispiel",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"}],\
                          "nextCursor": null,\
                          "hasMore": false}"""),
                  @ExampleObject(
                      name = "suche",
                      summary = "Mit q=musterfrau: Teiltreffer auf loginName oder fullName",
                      value =
                          """
                          {"items": [\
                          {"userRef": "660e8400-e29b-41d4-a716-446655440001",\
                           "loginName": "erika.musterfrau@example.com",\
                           "fullName": "Erika Musterfrau",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"}],\
                          "nextCursor": null,\
                          "hasMore": false}"""),
                  @ExampleObject(
                      name = "erste-seite-mit-weiteren",
                      summary = "Mit limit=2: erste Seite, weitere Seiten vorhanden",
                      value =
                          """
                          {"items": [\
                          {"userRef": "550e8400-e29b-41d4-a716-446655440000",\
                           "loginName": "max.mustermann@example.com",\
                           "fullName": "Max Mustermann",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"},\
                          {"userRef": "660e8400-e29b-41d4-a716-446655440001",\
                           "loginName": "erika.musterfrau@example.com",\
                           "fullName": "Erika Musterfrau",\
                           "firmId": "9b1c7e2a-5d3f-4a8b-9c6d-7e8f9a0b1c2d"}],\
                          "nextCursor": "NjYwZTg0MDAtZTI5Yi00MWQ0LWE3MTYtNDQ2NjU1NDQwMDAx",\
                          "hasMore": true}""")
                })),
    @ApiResponse(
        responseCode = "400",
        description =
            "Ungueltiger cursor, nicht-numerisches limit, firmId ist syntaktisch keine UUID oder"
                + " die Firma ist unbekannt bzw. nicht zulaessig (nicht in GET"
                + " /api/v1/tasks/participant-firms).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "ungueltiger-cursor",
                      summary = "cursor ist nicht dekodierbar",
                      value =
                          """
                          {"timestamp": "2026-12-06T10:00:00.123456",\
                           "status": 400,\
                           "error": "Bad Request",\
                           "message": "Ungueltiger cursor.",\
                           "path": "/api/v1/tasks/participants",\
                           "errorKey": "NOVA_VALIDATION_FAILED",\
                           "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",\
                           "details": [\
                           "io.keel.framework.api.validation.EntityValidationException: \
                           Ungueltiger cursor."]}"""),
                  @ExampleObject(
                      name = "firma-nicht-zulaessig",
                      summary = "firmId nennt eine unzulaessige oder unbekannte Firma",
                      value =
                          """
                          {"timestamp": "2026-12-06T10:00:00.123456",\
                           "status": 400,\
                           "error": "Bad Request",\
                           "message": "Diese Firma kann nicht beteiligt werden.",\
                           "path": "/api/v1/tasks/participants",\
                           "errorKey": "NOVA_VALIDATION_FAILED",\
                           "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",\
                           "details": [\
                           "io.keel.framework.api.validation.EntityValidationException: \
                           Diese Firma kann nicht beteiligt werden."]}"""),
                  @ExampleObject(
                      name = "ungueltige-uuid",
                      summary = "firmId ist syntaktisch keine UUID",
                      value =
                          """
                          {"timestamp": "2026-12-06T10:00:00.123456",\
                           "status": 400,\
                           "error": "Bad Request",\
                           "message": "Der URL-Parameter 'firmId' hat einen ungültigen Wert. \
                           Ein Wert vom Typ 'UUID' wird erwartet.",\
                           "path": "/api/v1/tasks/participants",\
                           "errorKey": "NOVA_TYPE_MISMATCH",\
                           "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",\
                           "details": ["Wert: 'abc'"]}""")
                })),
    @ApiResponse(responseCode = "401", description = "Kein oder ungueltiges JWT."),
    @ApiResponse(
        responseCode = "403",
        description = "Fehlende Berechtigung task-management:TASK_READ.",
        content =
            @Content(
                mediaType = "application/json",
                examples =
                    @ExampleObject(
                        name = "fehlende-berechtigung",
                        summary = "Permission task-management:TASK_READ fehlt",
                        value =
                            """
                            {"timestamp": "2026-11-10T14:13:16.4007581",\
                             "status": 403,\
                             "error": "Forbidden",\
                             "message": "Zugriff verweigert. Sie haben nicht die erforderlichen \
                            Berechtigungen, um diese Aktion auszuführen.",\
                             "path": "/task-management/api/v1/tasks/participants",\
                             "errorKey": "NOVA_ACCESS_DENIED",\
                             "traceId": null}""")))
  })
  @GetMapping("/participants")
  @RequiresPermission(TaskManagementPermissions.TASK_READ)
  public ResponseEntity<ParticipantPage> searchParticipants(
      @Parameter(
              description =
                  "Suchfilter: Teiltreffer (enthaelt) auf loginName ODER fullName,"
                      + " Gross-/Kleinschreibung egal (gemaess DB-Kollation). Leer oder nur"
                      + " Leerzeichen = kein Filter (alle aktiven Benutzer). Auch eine"
                      + " vollstaendige Mailadresse ist nur ein Teiltreffer-Filter, kein exakter"
                      + " Lookup (z.B. trifft anna@ auch hanna@).",
              example = "musterfrau")
          @RequestParam(required = false)
          final String q,
      @Parameter(
              description =
                  "Opaker Cursor. Den nextCursor der vorigen Antwort unveraendert UND mit"
                      + " identischem q weitergeben (wird serverseitig nicht geprueft; ein"
                      + " anderes q fuehrt zu uebersprungenen Treffern). Leer = erste Seite."
                      + " Ungueltiger Cursor -> 400.")
          @RequestParam(required = false)
          final String cursor,
      @Parameter(
              description =
                  "Seitengroesse. Default 50; Werte ausserhalb [1,100] werden geklemmt (0 -> 1,"
                      + " 500 -> 100).")
          @RequestParam(required = false, defaultValue = "50")
          final int limit,
      @Parameter(
              description =
                  "Optional: UUID der Firma, deren aktive Benutzer gesucht werden. Ohne Angabe"
                      + " (oder mit der UUID des eigenen Mandanten) gilt der eigene Mandant. Sonst"
                      + " nur eine zulaessige fremde Firma aus GET"
                      + " /api/v1/tasks/participant-firms (Feld firmId); jeder Eintrag traegt"
                      + " dann diese firmId, die beim Aufnehmen als Firmenangabe"
                      + " (participantFirms bzw. assigneeFirms) mitzugeben ist. Unbekannte oder"
                      + " nicht zulaessige Firma -> 400; syntaktisch keine UUID -> 400. Beim"
                      + " Blaettern mit cursor dieselbe firmId weitergeben.",
              example = "3f6c2a1e-8b4d-4e2f-9a7c-1d2e3f4a5b6c")
          @RequestParam(name = "firmId", required = false)
          final UUID firmId) {

    // Akteurdaten vor jedem Mandantenwechsel lesen
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final ParticipantPage page = searchService.search(actor.tenant(), firmId, q, cursor, limit);
    return ResponseEntity.ok(page);
  }

  /**
   * Listet die fremden Firmen, deren aktive Benutzer der eigene Mandant jetzt an Aufgaben
   * beteiligen darf (Intake #153, Thema {@code tm-foreign-participant-picker}). Liefert nie 404;
   * ohne zulaessige Firma ist die Antwort eine leere Liste.
   *
   * @return 200 OK mit den zulaessigen Firmen, nach Name und UUID sortiert
   */
  @Operation(
      operationId = "listParticipantFirms",
      summary = "Zulässige fremde Firmen für Beteiligte auflisten",
      description =
          """
          Liefert die FREMDEN FIRMEN, deren aktive Benutzer der eigene Mandant (Mandant aus dem \
          JWT) jetzt als Beteiligte oder Zuständige seiner Aufgaben aufnehmen darf. Grundlage ist \
          dieselbe Aufnahme-Regel wie beim Aufnehmen: PROVIDER (der eigene Mandant ist gerade \
          Dienstleister der Firma) und GROUP (gemeinsame oberste Konzernmutter am heutigen Tag). \
          Je Firma stehen alle zutreffenden Gründe in reasons (PROVIDER vor GROUP).

          Der eigene Mandant ist nie enthalten. Firmen ohne aktiven Stammsatz fehlen. Die Liste \
          ist nach Name (ohne Groß-/Kleinschreibung, Firmen ohne Namen zuletzt) und dann nach \
          firmId sortiert. Es gibt keine Seiten; ohne zulässige Firma ist die Antwort eine leere \
          Liste (200). Die Gültigkeit wird bei jedem Aufruf neu ausgewertet, ohne Cache.""")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Zulässige fremde Firmen; leer, wenn der Mandant keine beteiligen darf.",
        content =
            @Content(
                mediaType = "application/json",
                array =
                    @ArraySchema(schema = @Schema(implementation = ParticipantFirmSummary.class)),
                examples = {
                  @ExampleObject(
                      name = "firmen",
                      summary = "Zwei zulässige Firmen, eine aus beiden Gründen",
                      value = ParticipantFirmApiExamples.FIRMS),
                  @ExampleObject(
                      name = "leer",
                      summary = "Keine zulässige Firma",
                      value = ParticipantFirmApiExamples.EMPTY)
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Kein oder ungültiges JWT.",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = ParticipantFirmApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = "Fehlende Berechtigung task-management:TASK_READ.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantFirmApiExamples.FORBIDDEN)))
  })
  @GetMapping("/participant-firms")
  @RequiresPermission(TaskManagementPermissions.TASK_READ)
  public ResponseEntity<List<ParticipantFirmSummary>> listParticipantFirms() {
    final CurrentActor actor = CurrentActor.require(userAccessor);
    return ResponseEntity.ok(firmService.list(actor.tenant().id()));
  }
}
