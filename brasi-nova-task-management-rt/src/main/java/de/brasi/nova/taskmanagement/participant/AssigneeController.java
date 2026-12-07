package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.inbox.model.ArchiveSearchPageSchema;
import de.brasi.nova.taskmanagement.participant.model.AssigneeUpdateInput;
import de.brasi.nova.taskmanagement.participant.model.ExitInput;
import de.brasi.nova.taskmanagement.participant.model.ParticipantAddInput;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import de.brasi.nova.taskmanagement.task.TaskHateoas;
import de.brasi.nova.taskmanagement.web.LockConflictApiExamples;
import de.brasi.nova.taskmanagement.web.TranslatesLockConflicts;
import io.keel.framework.api.hateoas.annotation.HateoasLinkTarget;
import io.keel.framework.api.security.permission.RequiresPermission;
import io.keel.framework.web.exception.ApiError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Handgeschriebener Facade-Controller fuer Assignee-Verwaltung und Austritt (arch-v2 Abschnitt 7).
 *
 * <p>Die Admin-/Voll-Endpunkte ({@code updateAssignees}, {@code addParticipants}) tragen eine
 * {@link RequiresPermission}-Annotation (arch-v2 Abschnitt 8). {@code exit} ist seit dem
 * Standard-Selfservice (Slice 4) nur noch authenticated-only (anonym -&gt; 401 ueber die
 * KSF-Filter-Chain); der objekt-level Membership-Guard im {@link AssigneeService} ersetzt das grobe
 * Permission-Gate (grant-freier WRITE-Member darf austreten/uebergeben, die Handover-Grenze bleibt
 * TASK_WRITE-geschuetzt). Actor-UUID kommt ausschliesslich aus dem Security-Context, NIEMALS aus
 * Client-Eingabedaten.
 */
@RestController
@TranslatesLockConflicts(message = TranslatesLockConflicts.TASK)
@RequestMapping("/api/v1/tasks")
public class AssigneeController {

  /**
   * Gemeinsamer OpenAPI-Hinweis: fremde Nutzer (aus einer betreuten Firma, Intake #153, Thema 5)
   * erhalten bei laufender Beziehung ASSIGN, UNASSIGN, PARTICIPANT und REMOVED in ihrer eigenen
   * Firma; bei beendeter Beziehung und fuer die eigene Handlung entfaellt die Benachrichtigung.
   */
  private static final String FOREIGN_NOTIFICATION =
      " Fremde Nutzer (Nutzer einer betreuten Firma) erhalten bei Zuweisung, Abwahl, Aufnahme und"
          + " Entfernen die Benachrichtigung (ASSIGN, UNASSIGN, PARTICIPANT, REMOVED) in ihrer"
          + " eigenen Firma (Inbox ihres Mandanten), solange die Beziehung zur Firma der Aufgabe"
          + " laeuft (Dienstleister oder gemeinsamer Konzern). Ist die Beziehung beendet, entfaellt"
          + " die Benachrichtigung; Verlauf und Teilnehmerzeile entstehen trotzdem. Ueber die"
          + " eigene Handlung des Aufrufers gibt es nie eine Benachrichtigung.";

  /**
   * Gemeinsamer OpenAPI-Hinweis fuer den 403-Grund eines fremden Teilnehmers der Aufgabe (Intake
   * #153, Thema 5).
   */
  private static final String FOREIGN_OWNER_ONLY_403 =
      " Ebenfalls 403: der Aufrufer ist fremder Teilnehmer der Aufgabe (Nutzer einer betreuten"
          + " Firma); nur die Eigentuemerseite nimmt auf, weist zu und entfernt.";

  private final AssigneeService assigneeService;

  /** Konstruktor-Injektion des {@link AssigneeService}. */
  public AssigneeController(final AssigneeService assigneeService) {
    this.assigneeService = assigneeService;
  }

  /**
   * Aktualisiert die Assignee-Menge einer Aufgabe (PUT-Semantik: Ziel-Menge).
   *
   * <p>Neue Assignees erhalten eine ASSIGN-Notification und werden fuer diese Aufgabe entstummt
   * (der Mute-Marker wird zurueckgesetzt, Folge von Intake #158); unveraendert bleibende Assignees
   * behalten ihren Mute. Abgewaehlte werden mit EXIT_KIND=UNSUBSCRIBED markiert. Eine ausgetretene
   * oder deaktivierte Teilnehmerzeile einer neu zugewiesenen Person wird reaktiviert (Intake #163).
   * Abgewaehlte Personen erhalten eine UNASSIGN-Benachrichtigung (auch ein ausgelassener
   * Ersteller), ausser der Akteur selbst; sie ist von der Stummschaltung ausgenommen (Intake #188).
   *
   * @param id externe UUID der Aufgabe
   * @param input Ziel-Assignee-Menge
   * @return 204 No Content
   */
  @Operation(
      summary = "Assignees aktualisieren",
      description =
          "Ersetzt die aktuelle Assignee-Menge durch die gewuenschte Ziel-Menge (PUT-Set-Semantik)."
              + " Neu zugewiesene Benutzer des Mandanten der Aufgabe erhalten eine"
              + " ASSIGN-Notification."
              + " Neu zugewiesene Benutzer werden fuer diese Aufgabe entstummt: eine zuvor gesetzte"
              + " Stummschaltung (PUT /api/v1/tasks/{id}/mute) wird aufgehoben; das gilt auch fuer"
              + " zuvor ausgetretene oder als reine Teilnehmer gefuehrte Benutzer, die jetzt"
              + " zugewiesen werden. Assignees, die in der Ziel-Menge unveraendert bleiben, behalten"
              + " ihre Stummschaltung."
              + " Zuvor ausgetretene Personen oder solche mit deaktivierter Teilnehmerzeile (der"
              + " Benutzer selbst ist aktiv) werden dabei wieder als Assignee aufgenommen."
              + " Ein ausgelassener Creator wird nur de-assigned und bleibt Mitglied der Aufgabe"
              + " (kein Austritt)."
              + " Firmen je Person: ein Eintrag in assigneeFirms allein wechselt die Firma (die"
              + " Person ist danach genau aus dieser Firma zustaendig, die bisherige"
              + " Zustaendigkeit wird abgewaehlt). Paare in assigneeMemberships, auch zusammen"
              + " mit einem Eintrag in assigneeFirms, werden vereinigt; Ziel ist genau diese"
              + " Firmenmenge, so ist eine Person in einem Aufruf ueber mehrere Firmen"
              + " zustaendig. Ohne jede Firmenangabe bleiben bestehende Zustaendigkeiten"
              + " unveraendert."
              + " Abgewaehlte Personen erhalten eine UNASSIGN-Benachrichtigung (auch ein"
              + " ausgelassener Ersteller), ausser der Akteur selbst. Sie ist von der"
              + " Stummschaltung ausgenommen."
              + FOREIGN_NOTIFICATION)
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Assignees erfolgreich aktualisiert."),
    @ApiResponse(
        responseCode = "400",
        description = "Ungueltige Eingabe (z.B. unbekannte Benutzer-UUID, null-Elemente).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.BAD_REQUEST_ASSIGNEES))),
    @ApiResponse(
        responseCode = "401",
        description = "Kein oder ungueltiges JWT.",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = ParticipantApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = "Fehlende TASK_WRITE-Berechtigung." + FOREIGN_OWNER_ONLY_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.FORBIDDEN_ASSIGNEES))),
    @ApiResponse(
        responseCode = "404",
        description =
            "Aufgabe nicht gefunden, fremder Mandant oder keine aktive Mitgliedschaft (neutral"
                + " maskiert).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.NOT_FOUND_ASSIGNEES))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Mehrere Ursachen, in allen Faellen wurde nichts geaendert. (1) Nebenlaeufiger"
                + " Versionskonflikt: paralleler Schreibzugriff auf die Aufgabe, z. B. gleichzeitige"
                + " Mitgliederaenderung, Kommentar oder Patch; die Anfrage gegen den frischen Stand"
                + " wiederholen. (2) Die vorhandene Teilnehmerzeile einer neu zuzuweisenden Person"
                + " ist keine PERSON-Zeile des Mandanten (TEAM-Zeile oder fremder Mandant,"
                + " Datenfehler); sie wird nicht ueberschrieben und die Anfrage scheitert, bis der"
                + " Datenbestand bereinigt ist. (3) Gleichzeitiger Insert: beim Speichern einer"
                + " neuen Teilnehmerzeile derselben Person tritt ein Unique- oder Sequenzkonflikt"
                + " auf, noch bevor die Aufgabe gespeichert wird; die Anfrage wiederholen."
                + " Ausgetretene Personen oder solche mit deaktivierter Teilnehmerzeile (bei"
                + " aktivem Benutzer) sind kein Konfliktgrund: sie werden reaktiviert."
                + " (4) Sequenzkonflikt von Verlauf oder Benachrichtigung: jede neu zugewiesene und"
                + " jede abgewaehlte Person schreibt einen Verlaufseintrag, jede abgewaehlte Person"
                + " ausser dem Akteur zusaetzlich eine UNASSIGN-Benachrichtigung (fremde Nutzer"
                + " einer betreuten Firma nur bei laufender Beziehung, in ihrer eigenen Firma);"
                + " daher kann auch ein PUT, der nur eine Zuweisung entfernt, mit 409 scheitern."
                + LockConflictApiExamples.HISTORY_SEQUENCE_CONFLICT
                + LockConflictApiExamples.DESCRIPTION_SUFFIX,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.CONFLICT_ASSIGNEES)))
  })
  @PutMapping("/{id}/assignees")
  @HateoasLinkTarget(TaskHateoas.Targets.UPDATE_ASSIGNEES)
  @RequiresPermission(TaskManagementPermissions.TASK_WRITE)
  public ResponseEntity<Void> updateAssignees(
      @Parameter(description = "Externe UUID der Aufgabe.", required = true) @PathVariable
          final UUID id,
      @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description = "Gewuenschte Ziel-Menge der Assignees (ersetzt den aktuellen Stand).",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = AssigneeUpdateInput.class),
                      examples = {
                        @ExampleObject(
                            name = "zuweisen",
                            summary = "Zwei Benutzer als Assignees setzen",
                            description =
                                "Neu hinzukommende Benutzer werden zugewiesen und entstummt;"
                                    + " nicht mehr genannte Assignees werden abgewaehlt.",
                            value =
                                "{\"assignees\":[\""
                                    + ParticipantApiExamples.USER_REF_A
                                    + "\",\""
                                    + ParticipantApiExamples.USER_REF_B
                                    + "\"]}"),
                        @ExampleObject(
                            name = "mit-firma",
                            summary = "Assignee aus einer betreuten Firma",
                            description =
                                "assigneeFirms nennt die Firma je Benutzer; nicht genannte"
                                    + " Benutzer gehoeren zum Mandanten der Aufgabe. Ein Benutzer"
                                    + " einer fremden Firma wird nur aufgenommen, wenn eine"
                                    + " Aufnahme-Regel zulaesst (derzeit: Dienstleister).",
                            value = ParticipantApiExamples.ASSIGNEES_WITH_FIRM),
                        @ExampleObject(
                            name = "mehrere-firmen",
                            summary = "Assignee ueber mehrere Firmen",
                            description =
                                "assigneeMemberships nennt Paare aus Benutzer und Firma; Benutzer"
                                    + " B ist danach genau ueber den Mandanten der Aufgabe und die"
                                    + " betreute Firma zustaendig. Zustaendigkeiten ueber andere"
                                    + " Firmen werden abgewaehlt.",
                            value = ParticipantApiExamples.ASSIGNEES_WITH_MEMBERSHIPS),
                        @ExampleObject(
                            name = "alle-abwaehlen",
                            summary = "Alle Nicht-Creator-Assignees abwaehlen",
                            description =
                                "Ein leeres Array leert die Menge; ein Creator wird nur"
                                    + " de-assigned und bleibt Mitglied.",
                            value = "{\"assignees\":[]}")
                      }))
          @RequestBody
          final AssigneeUpdateInput input) {
    assigneeService.updateAssignees(id, input);
    return ResponseEntity.noContent().build();
  }

  /**
   * Aktueller Akteur verlaesst die Aufgabe (HANDOVER oder UNSUBSCRIBED).
   *
   * <p>Bei HANDOVER werden die {@code handedOverToIds} zu Assignees und erhalten eine
   * HANDOVER-Notification. Ziele, die vorher kein aktiver Assignee waren, werden zudem fuer diese
   * Aufgabe entstummt (Mute-Marker zurueckgesetzt, Folge von Intake #158); ein bereits aktiver
   * Assignee behaelt seinen Mute. Der Akteur wird de-assignt. Mit {@code shouldStay=true} bleibt
   * der Akteur reiner Teilnehmer (kein Austritt). Ein Creator kann die Aufgabe nur per HANDOVER mit
   * {@code shouldStay=true} abgeben (sonst 409).
   *
   * @param id externe UUID der Aufgabe
   * @param input Austritts-Eingabe (exitKind, handedOverToIds, shouldStay)
   * @return 204 No Content
   */
  @Operation(
      summary = "Aufgabe verlassen / uebergeben",
      description =
          "Der angemeldete Benutzer verlaesst die Aufgabe oder uebergibt sie."
              + " exitKind: HANDOVER (Aufgabe uebergeben) oder UNSUBSCRIBED (Aufgabe abgemeldet)."
              + " Bei HANDOVER werden handedOverToIds zu Assignees."
              + " Ziele, die vorher kein aktiver Assignee waren, werden dabei fuer diese Aufgabe"
              + " entstummt: eine zuvor gesetzte Stummschaltung (PUT /api/v1/tasks/{id}/mute)"
              + " wird aufgehoben. Ein Ziel, das bereits aktiver Assignee ist, behaelt seine"
              + " Stummschaltung. Die HANDOVER-Benachrichtigung erreicht alle Ziele ohnehin."
              + " shouldStay=true laesst den Akteur als reinen Teilnehmer verbleiben (kein"
              + " Austritt). Der Creator kann die Aufgabe nur per HANDOVER mit shouldStay=true"
              + " abgeben (ansonsten 409).")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Aufgabe erfolgreich verlassen/uebergeben."),
    @ApiResponse(
        responseCode = "400",
        description =
            "Ungueltige Eingabe: UNSUBSCRIBED mit handedOverToIds/shouldStay; shouldStay=true ohne"
                + " Ziele; Selbstziel; unbekannte/fremde Ziel-UUID; mehr als 100 Ziele;"
                + " null-Element.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.BAD_REQUEST_EXIT))),
    @ApiResponse(
        responseCode = "401",
        description = "Kein oder ungueltiges JWT.",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = ParticipantApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description =
            "Standard-Selfservice (Slice 4): der Akteur ist bestaetigtes Mitglied, aber ein"
                + " HANDOVER-Ziel ist noch kein WRITE-Member (neu/ausgetreten/inaktiv/TEAM/fremder"
                + " Mandant) -> die Ziel-Einfuehrung erfordert TASK_WRITE.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.FORBIDDEN_EXIT))),
    @ApiResponse(
        responseCode = "404",
        description =
            "Aufgabe nicht gefunden, fremder Mandant oder keine aktive Mitgliedschaft (neutral"
                + " maskiert).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.NOT_FOUND_EXIT))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Der Creator kann die Aufgabe nur per HANDOVER mit shouldStay=true abgeben;"
                + " ensureAssignee-Auswahlvertrag fail-closed (Ziel-Zeile TEAM oder fremdes"
                + " Basis-TENANT_ID); oder nebenlaeufiger Versionskonflikt (Retry gegen frischen"
                + " Stand)."
                + LockConflictApiExamples.DESCRIPTION_SUFFIX,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.CONFLICT_EXIT)))
  })
  @PostMapping("/{id}/exit")
  @HateoasLinkTarget(TaskHateoas.Targets.EXIT)
  public ResponseEntity<Void> exit(
      @Parameter(description = "Externe UUID der Aufgabe.", required = true) @PathVariable
          final UUID id,
      @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description = "Art des Austritts, Uebergabeziele und optionaler Verbleib.",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = ExitInput.class),
                      examples = {
                        @ExampleObject(
                            name = "uebergeben",
                            summary = "Aufgabe an einen Benutzer uebergeben und verlassen",
                            description =
                                "Das Ziel wird Assignee (entstummt, falls es vorher kein aktiver"
                                    + " Assignee war); der Akteur verlaesst die Aufgabe.",
                            value =
                                "{\"exitKind\":\"HANDOVER\",\"handedOverToIds\":[\""
                                    + ParticipantApiExamples.USER_REF_B
                                    + "\"],\"shouldStay\":false}"),
                        @ExampleObject(
                            name = "abmelden",
                            summary = "Aufgabe abmelden",
                            description = "Der Akteur meldet sich von der Aufgabe ab.",
                            value = "{\"exitKind\":\"UNSUBSCRIBED\"}")
                      }))
          @RequestBody
          final ExitInput input) {
    assigneeService.exit(id, input);
    return ResponseEntity.noContent().build();
  }

  /**
   * Fuegt Benutzer additiv als Teilnehmer der Aufgabe hinzu (idempotent).
   *
   * <p>Verleiht ausschliesslich die Teilnehmer-Rolle (PARTICIPANT_FLAG), NIE die Assignee-Rolle.
   * Bereits aktive Teilnehmer werden uebersprungen; ein leeres Array ist ein No-Op. Jede
   * tatsaechlich neu hinzugefuegte oder aus dem Austritt reaktivierte Person erhaelt eine
   * PARTICIPANT-Benachrichtigung (Intake #147); der Akteur und schon aktive Mitglieder nicht. Der
   * Typ ist von der Stummschaltung ausgenommen, das Hinzufuegen hebt einen Mute nicht auf.
   *
   * @param id externe UUID der Aufgabe
   * @param input hinzuzufuegende Teilnehmer-UUIDs
   * @return 204 No Content
   */
  @Operation(
      summary = "Teilnehmer hinzufuegen",
      description =
          "Fuegt die angegebenen Benutzer additiv als Teilnehmer der Aufgabe hinzu (idempotent)."
              + " Verleiht ausschliesslich die Teilnehmer-Rolle, nicht die Assignee-Rolle."
              + " Bereits aktive Mitglieder der Aufgabe werden uebersprungen; ein leeres Array ist"
              + " ein No-Op. Zuvor ausgetretene Personen oder solche mit deaktivierter Teilnehmerzeile"
              + " (der Benutzer selbst ist aktiv) werden als reine Teilnehmer"
              + " reaktiviert."
              + " Jede Person, die dabei tatsaechlich neu hinzukommt oder reaktiviert wird, erhaelt"
              + " eine Benachrichtigung vom Typ PARTICIPANT (gespeichert, abrufbar ueber"
              + " GET /api/v1/notifications; zusaetzlich nach dem Commit nach bestem Bemuehen"
              + " per WebSocket an offene Sitzungen mit Recht NOTIFICATION_READ); der aufrufende"
              + " Benutzer selbst und bereits aktive Mitglieder"
              + " erhalten keine, ein wiederholter Aufruf loest keine weitere aus. PARTICIPANT ist"
              + " direkt persoenlich und von der Stummschaltung ausgenommen: die Benachrichtigung"
              + " kommt auch bei einer stummgeschalteten Aufgabe an, das Hinzufuegen hebt die"
              + " Stummschaltung aber nicht auf (anders als eine neue Zuweisung). Alles oder"
              + " nichts: ist eine UUID kein aktiver Benutzer des Mandanten, wird niemand"
              + " hinzugefuegt und niemand benachrichtigt (400)."
              + " Firmen je Person: Eintrag in participantFirms und Paare in"
              + " participantMemberships werden vereinigt; die Person wird je Firma aufgenommen"
              + " (Benachrichtigung je Firma). Der POST fuegt nur hinzu und waehlt nie ab:"
              + " bestehende Beteiligungen ueber andere Firmen bleiben."
              + FOREIGN_NOTIFICATION)
  @ApiResponses({
    @ApiResponse(
        responseCode = "204",
        description =
            "Teilnehmer erfolgreich hinzugefuegt (oder No-Op); neu hinzugekommene Personen sind"
                + " benachrichtigt (fremde Nutzer in ihrer eigenen Firma, nur bei laufender"
                + " Beziehung)."),
    @ApiResponse(
        responseCode = "400",
        description =
            "Ungueltige Eingabe: UUID ist kein aktiver Benutzer des Mandanten (unbekannt, fremder"
                + " Mandant, inaktiv), Feld participantIds fehlt oder ist null, null-Element,"
                + " mehr als 100 Eintraege, kein gueltiges JSON oder keine UUID im Pfad.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "unbekannter-benutzer",
                      summary = "UUID ist kein aktiver Benutzer des Mandanten",
                      value = ParticipantApiExamples.BAD_REQUEST_PARTICIPANTS),
                  @ExampleObject(
                      name = "participantIds-fehlt",
                      summary = "Body ohne das Pflichtfeld participantIds",
                      value = ParticipantApiExamples.BAD_REQUEST_PARTICIPANTS_BODY)
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Kein oder ungueltiges JWT.",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = ParticipantApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description = "Fehlende TASK_WRITE-Berechtigung." + FOREIGN_OWNER_ONLY_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.FORBIDDEN_PARTICIPANTS))),
    @ApiResponse(
        responseCode = "404",
        description =
            "Aufgabe nicht gefunden, fremder Mandant oder keine aktive Mitgliedschaft des"
                + " Aufrufers (neutral maskiert).",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.NOT_FOUND_PARTICIPANTS))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Mehrere Ursachen, in allen Faellen wurde nichts geaendert. (1) Nebenlaeufiger Konflikt:"
                + " paralleler Schreibzugriff auf die Aufgabe (Versionskonflikt), z. B. ein"
                + " gleichzeitiges Hinzufuegen einer anderen Person, eine Mitgliederaenderung oder"
                + " ein Austritt, auf dieselbe Teilnehmerzeile oder den persoenlichen Zustand der"
                + " Person bzw. gleichzeitiges erstes Hinzufuegen; die Anfrage gegen den frischen"
                + " Stand wiederholen (der Aufruf ist idempotent). Wird dieselbe Person gleichzeitig"
                + " hinzugefuegt, gelingen beide Aufrufe nur, wenn ihre Teilnehmerzeile schon"
                + " existiert (Reaktivierung); beim gleichzeitigen ersten Anlegen kann einer der"
                + " beiden Aufrufe 409 bekommen."
                + " (2) Die vorhandene Teilnehmerzeile einer Person ist keine PERSON-Zeile des"
                + " Mandanten (TEAM-Zeile oder fremder Mandant, Datenfehler); sie wird nicht"
                + " ueberschrieben und die Anfrage scheitert, bis der Datenbestand bereinigt ist."
                + " Ausgetretene Personen oder solche mit deaktivierter Teilnehmerzeile (bei aktivem"
                + " Benutzer) sind kein Konfliktgrund: sie werden"
                + " reaktiviert."
                + " (3) Sequenzkonflikt des Verlaufs: jede neu hinzugefuegte oder reaktivierte"
                + " Person schreibt einen Verlaufseintrag."
                + LockConflictApiExamples.HISTORY_SEQUENCE_CONFLICT
                + LockConflictApiExamples.DESCRIPTION_SUFFIX,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.CONFLICT_PARTICIPANTS)))
  })
  @PostMapping("/{id}/participants")
  @HateoasLinkTarget(TaskHateoas.Targets.ADD_PARTICIPANTS)
  @RequiresPermission(TaskManagementPermissions.TASK_WRITE)
  public ResponseEntity<Void> addParticipants(
      @Parameter(description = "Externe UUID der Aufgabe.", required = true) @PathVariable
          final UUID id,
      @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description =
                  "UUIDs der hinzuzufuegenden Benutzer (hoechstens 100, additiv, idempotent).",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = ParticipantAddInput.class),
                      examples = {
                        @ExampleObject(
                            name = "hinzufuegen",
                            summary = "Zwei Benutzer als Teilnehmer hinzufuegen",
                            description =
                                "Neu hinzukommende oder ausgetretene Benutzer werden Teilnehmer"
                                    + " und benachrichtigt; aktive Mitglieder werden"
                                    + " uebersprungen.",
                            value =
                                "{\"participantIds\":[\""
                                    + ParticipantApiExamples.USER_REF_A
                                    + "\",\""
                                    + ParticipantApiExamples.USER_REF_B
                                    + "\"]}"),
                        @ExampleObject(
                            name = "mit-firma",
                            summary = "Teilnehmer aus einer betreuten Firma",
                            description =
                                "participantFirms nennt die Firma je Benutzer; nicht genannte"
                                    + " Benutzer gehoeren zum Mandanten der Aufgabe. Ein Benutzer"
                                    + " einer fremden Firma wird nur aufgenommen, wenn eine"
                                    + " Aufnahme-Regel zulaesst (derzeit: Dienstleister).",
                            value = ParticipantApiExamples.PARTICIPANTS_WITH_FIRM),
                        @ExampleObject(
                            name = "mehrere-firmen",
                            summary = "Teilnehmer ueber mehrere Firmen",
                            description =
                                "participantMemberships nennt Paare aus Benutzer und Firma;"
                                    + " Benutzer B wird ueber den Mandanten der Aufgabe und die"
                                    + " betreute Firma aufgenommen. Der POST fuegt nur hinzu und"
                                    + " waehlt nie ab.",
                            value = ParticipantApiExamples.PARTICIPANTS_WITH_MEMBERSHIPS),
                        @ExampleObject(
                            name = "no-op",
                            summary = "Leeres Array",
                            description =
                                "Ein leeres Array aendert nichts und benachrichtigt niemanden.",
                            value = "{\"participantIds\":[]}")
                      }))
          @RequestBody
          final ParticipantAddInput input) {
    assigneeService.addParticipants(id, input);
    return ResponseEntity.noContent().build();
  }

  /**
   * Entfernt eine Person aus der Aufgabe (Intake #145, idempotent).
   *
   * <p>Nur der Ersteller und aktive Assignees duerfen entfernen; die Person tritt mit UNSUBSCRIBED
   * aus, verliert eine Zuweisung, behaelt aber den Lesezugriff auf das Archiv-Detail und erhaelt
   * eine REMOVED-Benachrichtigung. Mit {@code firmId} wird nur die Zeile dieser Firma entfernt
   * (Thema {@code tm-group-participants}), auch die Beteiligung ueber eine deaktivierte Firma. Den
   * Ablauf und die Fehlerfaelle beschreibt {@link AssigneeService#removeParticipant(UUID, UUID,
   * UUID)}.
   *
   * @param id externe UUID der Aufgabe
   * @param userId UUID der zu entfernenden Person
   * @param firmId optionale externe UUID der Firma, deren Zeile entfernt wird
   * @return 204 No Content
   */
  @Operation(
      summary = "Beteiligten entfernen",
      description =
          "Entfernt die Person userId aus der Aufgabe. Erlaubt nur dem Ersteller und aktiven"
              + " Assignees der Aufgabe. Ohne TASK_WRITE antwortet der Aufruf immer mit 403, auch"
              + " fuer Nicht-Mitglieder (die Rechtepruefung laeuft vor der Mitgliedschaftspruefung);"
              + " mit TASK_WRITE erhalten andere Mitglieder 403, Nicht-Mitglieder die neutrale"
              + " 404. Die Person tritt mit der Austrittsart UNSUBSCRIBED aus, genau wie"
              + " beim Weglassen in PUT /api/v1/tasks/{id}/assignees; war sie Assignee, verliert sie"
              + " die Zuweisung. Sie behaelt den Lesezugriff auf das Archiv-Detail der Aufgabe und"
              + " erhaelt eine Benachrichtigung vom"
              + " Typ REMOVED (gespeichert, abrufbar ueber GET"
              + " /api/v1/notifications; zusaetzlich nach dem Commit nach bestem Bemuehen per"
              + " WebSocket an offene Sitzungen mit Recht NOTIFICATION_READ). REMOVED ist direkt"
              + " persoenlich und von der Stummschaltung ausgenommen. Der aufrufende Benutzer"
              + " erhaelt keine Benachrichtigung. Idempotent: ist die Person unbekannt, nie"
              + " beteiligt gewesen oder bereits ausgetreten, antwortet der Aufruf mit 204 ohne"
              + " Aenderung und ohne Benachrichtigung. Der Ersteller kann nicht entfernt werden"
              + " (409); sich selbst entfernt man nicht hier, sondern ueber POST"
              + " /api/v1/tasks/{id}/exit (400)."
              + FOREIGN_NOTIFICATION)
  @ApiResponses({
    @ApiResponse(
        responseCode = "204",
        description =
            "Person entfernt und benachrichtigt (fremde Nutzer in ihrer eigenen Firma, nur bei"
                + " laufender Beziehung), oder keine Aenderung, weil sie nicht (mehr) beteiligt"
                + " ist."),
    @ApiResponse(
        responseCode = "400",
        description =
            "Der aufrufende Benutzer will sich selbst entfernen (stattdessen POST"
                + " /api/v1/tasks/{id}/exit verwenden), eine Pfadangabe ist keine UUID oder der"
                + " Query-Parameter firmId ist syntaktisch keine gueltige UUID.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.BAD_REQUEST_REMOVE))),
    @ApiResponse(
        responseCode = "401",
        description = "Kein oder ungueltiges JWT.",
        content =
            @Content(
                mediaType = "application/problem+json",
                schema = @Schema(implementation = ArchiveSearchPageSchema.Problem.class),
                examples = @ExampleObject(value = ParticipantApiExamples.UNAUTHORIZED))),
    @ApiResponse(
        responseCode = "403",
        description =
            "Fehlende TASK_WRITE-Berechtigung (immer 403, auch fuer Nicht-Mitglieder), oder der"
                + " aufrufende Benutzer hat TASK_WRITE und ist Mitglied der Aufgabe, aber weder"
                + " ihr Ersteller noch ein aktiver Assignee; es wurde nichts geaendert."
                + FOREIGN_OWNER_ONLY_403,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "kein-ersteller-oder-assignee",
                      summary = "Mitglied ohne Ersteller- oder Assignee-Rolle",
                      value = ParticipantApiExamples.FORBIDDEN_REMOVE_ROLE),
                  @ExampleObject(
                      name = "task-write-fehlt",
                      summary = "Berechtigung TASK_WRITE fehlt",
                      value = ParticipantApiExamples.FORBIDDEN_REMOVE)
                })),
    @ApiResponse(
        responseCode = "404",
        description =
            "Nur fuer Aufrufer mit TASK_WRITE: Aufgabe nicht gefunden, fremder Mandant oder keine"
                + " aktive Mitgliedschaft des Aufrufers (neutral maskiert). Ohne TASK_WRITE"
                + " antwortet immer 403.",
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = @ExampleObject(value = ParticipantApiExamples.NOT_FOUND_REMOVE))),
    @ApiResponse(
        responseCode = "409",
        description =
            "Mehrere Ursachen, in allen Faellen wurde nichts geaendert. (1) Die Person ist der"
                + " Ersteller der Aufgabe; er bleibt dauerhaft Mitglied. (2) Nebenlaeufiger"
                + " Versionskonflikt: paralleler Schreibzugriff auf die Aufgabe oder die"
                + " Teilnehmerzeile, z. B. gleichzeitige Mitgliederaenderung oder Austritt; die"
                + " Anfrage gegen den frischen Stand wiederholen (der Aufruf ist idempotent). (3)"
                + " Gleichzeitiger Insert: beim Anlegen des Historieneintrags oder der"
                + " Benachrichtigung tritt ein Sequenzkonflikt auf, noch bevor die Aufgabe"
                + " gespeichert wird; die Anfrage wiederholen."
                + LockConflictApiExamples.DESCRIPTION_SUFFIX,
        content =
            @Content(
                mediaType = "application/json",
                schema = @Schema(implementation = ApiError.class),
                examples = {
                  @ExampleObject(
                      name = "ersteller",
                      summary = "Der Ersteller kann nicht entfernt werden",
                      value = ParticipantApiExamples.CONFLICT_REMOVE_CREATOR),
                  @ExampleObject(
                      name = "versionskonflikt",
                      summary = "Nebenlaeufiger Versionskonflikt",
                      value = ParticipantApiExamples.CONFLICT_REMOVE)
                }))
  })
  @DeleteMapping("/{id}/participants/{userId}")
  @RequiresPermission(TaskManagementPermissions.TASK_WRITE)
  public ResponseEntity<Void> removeParticipant(
      @Parameter(description = "Externe UUID der Aufgabe.", required = true) @PathVariable
          final UUID id,
      @Parameter(
              description =
                  "UUID der zu entfernenden Person (Benutzer-UUID, wie in participantIds beim"
                      + " Hinzufuegen).",
              required = true)
          @PathVariable
          final UUID userId,
      @Parameter(
              description =
                  "Optional: UUID der Firma, deren Teilnehmerzeile der Person entfernt wird"
                      + " (Mandant der Aufgabe oder fremde Firma). Ohne Angabe gilt das bisherige"
                      + " Verhalten: zuerst die Zeile des Mandanten der Aufgabe, nur ohne sie alle"
                      + " fremden Zeilen der Person. Mit Angabe nur die Zeile dieser Firma, auch"
                      + " die Beteiligung ueber eine deaktivierte Firma; Zeilen anderer Firmen"
                      + " bleiben. Ist die Person in dieser Firma nicht"
                      + " beteiligt oder die Firma unbekannt, antwortet der Aufruf wie bei einer"
                      + " nicht beteiligten Person. Ein syntaktisch ungueltiger Wert (keine UUID)"
                      + " ergibt 400.",
              required = false)
          @RequestParam(name = "firmId", required = false)
          final UUID firmId) {
    assigneeService.removeParticipant(id, userId, firmId);
    return ResponseEntity.noContent().build();
  }
}
