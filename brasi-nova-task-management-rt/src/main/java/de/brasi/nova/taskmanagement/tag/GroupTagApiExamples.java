package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.web.TranslatesLockConflicts;

/**
 * OpenAPI-Beispieltexte (JSON) der Verbund-Tag-Pflege ({@code /api/v1/group-tags}, Intake #153,
 * Thema 4).
 *
 * <p>Compile-Zeit-Konstanten, weil Annotationswerte konstant sein muessen. Die Fehlerbeispiele
 * bilden die Antwort der KSF-Fehlerbehandlung ab (Schema {@code ApiError} mit {@code errorKey},
 * Karte {@code ksf/error-format}). Die Fehlertexte sind wortgleich mit {@link GroupTagService},
 * {@link TagCatalogService} und dem KSF-Rechte-Gate; wer dort einen Text aendert, zieht das
 * Beispiel nach.
 */
final class GroupTagApiExamples {

  private GroupTagApiExamples() {}

  /** Beispiel-UUID eines Verbund-Tags. */
  private static final String TAG_REF = "bb0e8400-e29b-41d4-a716-446655440020";

  /** Beispiel-UUID eines zweiten Verbund-Tags. */
  private static final String OTHER_TAG_REF = "bb0e8400-e29b-41d4-a716-446655440021";

  /** Pfad der Sammlung in den Fehlerbeispielen. */
  private static final String PATH_COLLECTION = "/api/v1/group-tags";

  /** Pfad eines einzelnen Verbund-Tags in den Fehlerbeispielen. */
  private static final String PATH_ITEM = PATH_COLLECTION + "/" + TAG_REF;

  /** Kopf der Fehlerbeispiele im {@code ApiError}-Format (Zeitstempel ohne Zeitzone). */
  private static final String ERROR_HEAD = "{\"timestamp\":\"2026-12-04T10:00:00.123456\",";

  /** Trace-ID der Fehlerbeispiele. */
  private static final String TRACE = "\"traceId\":\"4bf92f3577b34da6a3ce929d0e0e4736\",";

  /** Schluss der Fehlerbeispiele. */
  private static final String TAIL = "\"]}";

  /** 200: Pflegeliste der im Verbund sichtbaren Verbund-Tags. */
  static final String LIST =
      "[{\"id\":\""
          + TAG_REF
          + "\",\"name\":\"Verbund-Projekt\",\"severityCode\":\"PRIMARY\","
          + "\"color\":\"#60A5FA\",\"modelState\":{\"key\":\"ACTIVE\",\"label\":\"Aktiv\","
          + "\"color\":\"#22c55e\",\"icon\":\"check_circle\"}},"
          + "{\"id\":\""
          + OTHER_TAG_REF
          + "\",\"name\":\"Konzernrevision\",\"severityCode\":null,"
          + "\"color\":null,\"modelState\":{\"key\":\"DEACTIVE\",\"label\":\"Inaktiv\","
          + "\"color\":\"#71717a\",\"icon\":\"pause_circle\"}}]";

  /** Anfrage zum Anlegen eines Verbund-Tags (Name, Schweregrad, Farbe). */
  static final String CREATE_REQUEST =
      "{\"name\":\"Verbund-Projekt\",\"severityCode\":\"PRIMARY\",\"color\":\"#60A5FA\"}";

  /** Anfrage zum Aktualisieren eines Verbund-Tags (nur Name und Farbe, Rest bleibt). */
  static final String UPDATE_REQUEST = "{\"name\":\"Verbund-Vorhaben\",\"color\":\"#F87171\"}";

  /** 401: problem+json der Security-Filterkette (kein oder ungueltiges JWT). */
  static final String UNAUTHORIZED =
      "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,"
          + "\"detail\":\"Authentifizierung erforderlich\"}";

  /** 201: neue externe UUID des angelegten Verbund-Tags. */
  static final String CREATED = "{\"id\":\"" + TAG_REF + "\"}";

  /** Meldung der Namenspruefung (wortgleich mit {@code TagCatalogService#requireValidName}). */
  private static final String TEXT_NAME_EMPTY = "Tag-Name darf nicht leer sein.";

  /** 400: leerer Name. */
  static final String BAD_REQUEST_NAME =
      ERROR_HEAD
          + "\"status\":400,\"error\":\"Bad Request\",\"message\":\""
          + TEXT_NAME_EMPTY
          + "\",\"path\":\""
          + PATH_COLLECTION
          + "\",\"errorKey\":\"NOVA_VALIDATION_FAILED\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.validation.EntityValidationException: "
          + TEXT_NAME_EMPTY
          + TAIL;

  /** 403: Berechtigung GROUP_TAG_ADMIN fehlt (KSF-Rechte-Gate am Handler). */
  static final String FORBIDDEN =
      ERROR_HEAD
          + "\"status\":403,\"error\":\"Forbidden\",\"message\":\"Zugriff verweigert. Sie haben"
          + " nicht die erforderlichen Berechtigungen, um diese Aktion auszuführen.\",\"path\":\""
          + PATH_COLLECTION
          + "\",\"errorKey\":\"NOVA_ACCESS_DENIED\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.security.permission.PermissionDeniedException:"
          + " Fehlende Permission 'task-management:GROUP_TAG_ADMIN' für"
          + " GroupTagController#createGroupTag"
          + TAIL;

  /** 404: Verbund-Tag unbekannt, global, geloescht oder ausserhalb des Verbunds (maskiert). */
  static final String NOT_FOUND =
      ERROR_HEAD
          + "\"status\":404,\"error\":\"Not Found\",\"message\":\""
          + GroupTagService.NOT_FOUND_MESSAGE
          + "\",\"path\":\""
          + PATH_ITEM
          + "\",\"errorKey\":\"NOVA_NOT_FOUND\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.exception.EntityNotFoundException: "
          + GroupTagService.NOT_FOUND_MESSAGE
          + TAIL;

  /** Kopf eines fachlichen 409-Beispiels bis zur Meldung. */
  private static final String CONFLICT_HEAD =
      ERROR_HEAD + "\"status\":409,\"error\":\"Conflict\",\"message\":\"";

  /** Mitte eines fachlichen 409-Beispiels: Schluessel, Trace-ID und Beginn von details. */
  private static final String CONFLICT_MIDDLE =
      "\",\"errorKey\":\"NOVA_BUSINESS_RULE_VIOLATION\"," + TRACE + "\"details\":[\"";

  private static final String TEXT_NO_OWNER =
      "Verbund-Tag kann nicht angelegt werden: fuer den aktiven Mandanten ist"
          + " keine oberste Mutter als Eigentuemer ermittelbar.";

  private static final String TEXT_REFERENCED =
      "Verbund-Tag kann nicht geloescht werden: noch an 2 Aufgabe(n) referenziert. Entfernen Sie"
          + " den Tag zuerst von allen Aufgaben oder deaktivieren Sie ihn (POST .../deactivate).";

  /** 409 beim Anlegen: kein Verbund-Eigentuemer ermittelbar. */
  static final String CONFLICT_NO_OWNER =
      CONFLICT_HEAD
          + TEXT_NO_OWNER
          + "\",\"path\":\""
          + PATH_COLLECTION
          + CONFLICT_MIDDLE
          + TEXT_NO_OWNER
          + TAIL;

  /** 409 beim Loeschen: Verbund-Tag noch an Aufgaben referenziert. */
  static final String CONFLICT_REFERENCED =
      CONFLICT_HEAD
          + TEXT_REFERENCED
          + "\",\"path\":\""
          + PATH_ITEM
          + CONFLICT_MIDDLE
          + TEXT_REFERENCED
          + TAIL;

  /** 409 bei einem Sperrkonflikt der Datenbank (Uebersetzung durch TranslatesLockConflicts). */
  static final String CONFLICT_LOCK =
      CONFLICT_HEAD
          + TranslatesLockConflicts.TAG
          + "\",\"path\":\""
          + PATH_ITEM
          + "\",\"errorKey\":\"NOVA_BUSINESS_RULE_VIOLATION\"}";
}
