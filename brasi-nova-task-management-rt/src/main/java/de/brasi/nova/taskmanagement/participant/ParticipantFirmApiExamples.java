package de.brasi.nova.taskmanagement.participant;

/**
 * OpenAPI-Beispieltexte (JSON) der Operation {@code listParticipantFirms} ({@code GET
 * /api/v1/tasks/participant-firms}, Intake #153, Thema {@code tm-foreign-participant-picker}).
 *
 * <p>Compile-Zeit-Konstanten, weil Annotationswerte konstant sein muessen. Das 403-Beispiel bildet
 * die echte Antwort der KSF-Fehlerbehandlung ab (Schema {@code ApiError} mit {@code errorKey},
 * Karte {@code ksf/error-format}), das 401-Beispiel die problem+json-Antwort der
 * Security-Filterkette (Muster {@code DivisionCandidateApiExamples}).
 */
final class ParticipantFirmApiExamples {

  private ParticipantFirmApiExamples() {}

  /** Pfad der Operation in den Fehlerbeispielen. */
  private static final String PATH = "/api/v1/tasks/participant-firms";

  /** 200: zwei zulaessige Firmen, nach Name sortiert, eine aus beiden Gruenden. */
  static final String FIRMS =
      "[{\"firmId\":\"3f6c2a1e-8b4d-4e2f-9a7c-1d2e3f4a5b6c\",\"name\":\"Muster Handels GmbH\","
          + "\"reasons\":[\"PROVIDER\"]},"
          + "{\"firmId\":\"4a7d3b2f-9c5e-4f30-8b8d-2e3f4a5b6c7d\",\"name\":\"Muster Logistik AG\","
          + "\"reasons\":[\"PROVIDER\",\"GROUP\"]}]";

  /** 200: keine zulaessige Firma. */
  static final String EMPTY = "[]";

  /** 401: problem+json der Security-Filterkette (kein oder ungueltiges JWT). */
  static final String UNAUTHORIZED =
      "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,"
          + "\"detail\":\"Authentifizierung erforderlich\"}";

  /** 403: Berechtigung TASK_READ fehlt. */
  static final String FORBIDDEN =
      "{\"timestamp\":\"2026-12-06T10:00:00.123456\","
          + "\"status\":403,\"error\":\"Forbidden\",\"message\":\"Zugriff verweigert. Sie haben"
          + " nicht die erforderlichen Berechtigungen, um diese Aktion auszuführen.\",\"path\":\""
          + PATH
          + "\",\"errorKey\":\"NOVA_ACCESS_DENIED\","
          + "\"traceId\":\"4bf92f3577b34da6a3ce929d0e0e4736\","
          + "\"details\":[\"io.keel.framework.api.security.permission.PermissionDeniedException:"
          + " Fehlende Permission 'task-management:TASK_READ' für"
          + " ParticipantSearchController#listParticipantFirms\"]}";
}
