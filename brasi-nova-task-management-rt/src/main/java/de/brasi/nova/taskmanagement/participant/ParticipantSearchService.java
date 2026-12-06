package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.paging.KeysetCursor;
import de.brasi.nova.taskmanagement.participant.model.ParticipantPage;
import de.brasi.nova.taskmanagement.participant.model.ParticipantSummary;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.validation.EntityValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Suche nach aktiven Benutzern als Teilnehmer-Kandidaten (R-PART-KEYSET).
 *
 * <p>Tenant-scoped: ohne {@code firmId} im Request-Tenant-Kontext; mit der UUID einer zulaessigen
 * fremden Firma (Intake #153) unter deren Mandanten ({@link FirmTenantScope}).
 * Paginierung: Keyset-Cursor ueber {@code EXTERNALID ASC} (stabil, non-null, unique).
 * Limit: Default 50, geclampt auf [1, 100] (R-PART-KEYSET).
 * hasMore: Logik ueber limit+1-Abfrage.
 */
@Service
public class ParticipantSearchService {

  private static final Logger log = LoggerFactory.getLogger(ParticipantSearchService.class);

  /** Default-Limit (R-PART-KEYSET). */
  private static final int DEFAULT_LIMIT = 50;

  /** Maximales Limit (R-PART-KEYSET). */
  private static final int MAX_LIMIT = 100;

  /** Minimales Limit (R-PART-KEYSET). */
  private static final int MIN_LIMIT = 1;

  /** Meldung, wenn die gewaehlte Firma unbekannt oder nicht zulaessig ist (400). */
  static final String FIRM_NOT_ADMITTED = "Diese Firma kann nicht beteiligt werden.";

  private final UserReadRepository userReadRepository;
  private final FirmReadRepository firmReadRepository;
  private final ForeignParticipantPolicy foreignParticipantPolicy;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public ParticipantSearchService(
      final UserReadRepository userReadRepository,
      final FirmReadRepository firmReadRepository,
      final ForeignParticipantPolicy foreignParticipantPolicy) {
    this.userReadRepository = userReadRepository;
    this.firmReadRepository = firmReadRepository;
    this.foreignParticipantPolicy = foreignParticipantPolicy;
  }

  /**
   * Sucht nach aktiven Benutzern des eigenen Mandanten oder einer zulaessigen fremden Firma.
   *
   * <p>Ohne {@code firmId} oder mit der UUID des eigenen Mandanten laeuft die Suche wie bisher im
   * Request-Mandanten. Sonst wird die Firma unter {@code runAsSystem} per {@link
   * FirmReadRepository#findTenantIdByUuid} aufgeloest und gegen {@link
   * ForeignParticipantPolicy#mayAdmit} geprueft (dieselbe Regel wie beim Aufnehmen); unbekannt oder
   * nicht zulaessig ergibt 400. Die Seitenlogik laeuft dann ueber {@link FirmTenantScope} unter dem
   * Mandanten der Firma. Jeder Eintrag traegt die UUID seiner Firma.
   *
   * @param owner Request-Mandant (vor jedem Wechsel gelesen)
   * @param firmId optionale UUID der Firma, deren Benutzer gesucht werden
   * @param q Suchbegriff (null/blank = kein Filter)
   * @param cursor opaker Cursor (null/blank = erste Seite)
   * @param limit Seitengroesse (wird geclampt)
   * @return Seite der Teilnehmer-Zusammenfassungen
   * @throws EntityValidationException die Firma ist unbekannt oder nicht zulaessig (400)
   */
  public ParticipantPage search(
      final TenantInfo owner,
      final UUID firmId,
      final String q,
      final String cursor,
      final int limit) {
    if (firmId == null || firmId.equals(owner.uuid())) {
      return searchPage(owner.uuid(), q, cursor, limit);
    }
    final long firmTenantId =
        TenantContextHolder.runAsSystem(() -> firmReadRepository.findTenantIdByUuid(firmId))
            .filter(id -> foreignParticipantPolicy.mayAdmit(owner.id(), id))
            .orElseThrow(
                () -> {
                  log.debug(
                      "Kandidatensuche: Firma {} fuer Mandant {} unbekannt oder nicht zulaessig",
                      firmId,
                      owner.id());
                  return new EntityValidationException(FIRM_NOT_ADMITTED);
                });
    return FirmTenantScope.call(firmId, firmTenantId, () -> searchPage(firmId, q, cursor, limit));
  }

  /**
   * Seitenlogik im aktuell gesetzten Mandanten.
   *
   * <p>q blank/null = kein LIKE-Filter; q vorhanden = LIKE-Pattern {@code "%" + escape(q) + "%"}
   * (escape fuer {@code %}, {@code _}, {@code [}). Limit-Clamp: [1, 100] (Default 50).
   * First-Page vs. Keyset-Folgeseite anhand des {@code cursor}-Parameters.
   *
   * @param firmUuid UUID der Firma der gelesenen Benutzer (in jedem Eintrag)
   * @param q        Suchbegriff (null/blank = kein Filter)
   * @param cursor   opaker Cursor (null/blank = erste Seite)
   * @param limit    Seitengroesse (wird geclampt)
   * @return Seite der Teilnehmer-Zusammenfassungen
   */
  private ParticipantPage searchPage(
      final UUID firmUuid,
      final String q,
      final String cursor,
      final int limit) {

    // Limit clampen (R-PART-KEYSET): geclampt auf [1, 100]
    final int effectiveLimit = Math.max(MIN_LIMIT, Math.min(MAX_LIMIT, limit));

    // LIKE-Pattern aufbauen (null = kein Filter)
    final String likePattern = (q == null || q.isBlank()) ? null : "%" + escapeLike(q) + "%";

    final List<User> raw;

    if (cursor == null || cursor.isBlank()) {
      // Erste Seite (ohne Keyset-Praedikat)
      raw = userReadRepository.findFirstPage(likePattern, effectiveLimit + 1);
    } else {
      // Folgeseite: Cursor dekodieren (1 Token: EXTERNALID)
      final List<String> tokens = KeysetCursor.decode(cursor, 1);
      final UUID afterExternalId;
      try {
        afterExternalId = UUID.fromString(tokens.get(0));
      } catch (IllegalArgumentException e) {
        throw new EntityValidationException("Ungueltiger cursor.");
      }
      raw = userReadRepository.findPage(likePattern, afterExternalId, effectiveLimit + 1);
    }

    // hasMore-Logik
    final boolean hasMore = raw.size() > effectiveLimit;
    final List<User> page = hasMore ? raw.subList(0, effectiveLimit) : raw;

    // nextCursor aus dem letzten Element (EXTERNALID)
    final String nextCursor;
    if (hasMore) {
      final User last = page.get(page.size() - 1);
      nextCursor = KeysetCursor.encode(List.of(last.getUuid().toString()));
    } else {
      nextCursor = null;
    }

    // Entities mappen
    final List<ParticipantSummary> items = new ArrayList<>();
    for (final User u : page) {
      items.add(
          new ParticipantSummary(u.getUuid(), u.getLoginName(), u.getFullName(), firmUuid));
    }

    return new ParticipantPage(items, nextCursor, hasMore);
  }

  /**
   * Escaped Sonderzeichen fuer MSSQL-LIKE-Queries.
   *
   * <p>Escaped {@code %}, {@code _} und {@code [} durch Einklammern in eckige Klammern,
   * um unbeabsichtigte Wildcard-Interpretationen zu vermeiden.
   *
   * @param value der zu escapende Suchbegriff
   * @return der escapte Suchbegriff
   */
  static String escapeLike(final String value) {
    return value
        .replace("[", "[[]")
        .replace("%", "[%]")
        .replace("_", "[_]");
  }
}
