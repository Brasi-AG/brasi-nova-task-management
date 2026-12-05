package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.entity.TaskTag;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagRepository;
import de.brasi.nova.taskmanagement.tag.model.TagCreateInput;
import de.brasi.nova.taskmanagement.tag.model.TagModel;
import de.brasi.nova.taskmanagement.tag.model.TagUpdateInput;
import io.keel.framework.api.exception.BusinessRuleException;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.validation.EntityValidationException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pflege der Verbund-Tags (Intake #153, Thema 4, Ebene 2).
 *
 * <p>Ein Verbund-Tag gehoert der obersten Mutter eines Verbunds ({@code TASK_TAG.TENANT_ID} =
 * Eigentuemer, nie 0). Sichtbar und waehlbar ist er fuer alle Firmen, die mit dem Eigentuemer eine
 * oberste Mutter teilen ({@link TagVisibilityPolicy}); pflegen darf ihn, wer zusaetzlich {@code
 * GROUP_TAG_ADMIN} traegt ({@link GroupTagPermission}).
 *
 * <p>Reihenfolge je Einzelzugriff: Tag mandantenuebergreifend laden; unbekannt, global ({@code
 * TENANT_ID=0}), {@code LOGICALDELETED} oder fuer den aktiven Mandanten unsichtbar -&gt; 404; erst
 * danach die Rechtepruefung -&gt; 403. Gespeichert wird immer im Kontext des Eigentuemers.
 *
 * <p>Pruefungen von Name, Farbe und Schwere sind die des globalen Katalogs ({@link
 * TagCatalogService#newTag}, {@link TagCatalogService#applyUpdate}).
 */
@Service
public class GroupTagService {

  private static final Logger log = LoggerFactory.getLogger(GroupTagService.class);

  /** Meldung der 404-Ausnahme (neutral, verraet keine fremden Verbuende). */
  static final String NOT_FOUND_MESSAGE = "Verbund-Tag nicht gefunden.";

  private final TaskTagRepository tagRepository;
  private final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  private final TagCatalogService catalogService;
  private final TagVisibilityPolicy visibilityPolicy;
  private final GroupTagPermission permission;
  private final FirmReadRepository firmRepository;

  /**
   * Konstruktor-Injektion aller Abhaengigkeiten.
   *
   * @param tagRepository Tag-Repository (mandantenuebergreifende Abfragen)
   * @param tagAssignmentQueryRepository Zaehlung der Zuordnungen
   * @param catalogService Pruef- und Abbildungshelfer des globalen Katalogs
   * @param visibilityPolicy Verbund-Regel
   * @param permission Rechtepruefung GROUP_TAG_ADMIN
   * @param firmRepository Firmen-UUID zur ID (Eigentuemer-Kontext)
   */
  public GroupTagService(
      final TaskTagRepository tagRepository,
      final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository,
      final TagCatalogService catalogService,
      final TagVisibilityPolicy visibilityPolicy,
      final GroupTagPermission permission,
      final FirmReadRepository firmRepository) {
    this.tagRepository = tagRepository;
    this.tagAssignmentQueryRepository = tagAssignmentQueryRepository;
    this.catalogService = catalogService;
    this.visibilityPolicy = visibilityPolicy;
    this.permission = permission;
    this.firmRepository = firmRepository;
  }

  /**
   * Liefert alle Verbund-Tags ({@code ACTIVE} und {@code DEACTIVE}), die der aktive Mandant sehen
   * darf, nach BEZEICHNUNG sortiert.
   *
   * @return sichtbare Verbund-Tags als Modell-DTOs
   * @throws BusinessRuleException ohne Mandanten-Kontext
   */
  public List<TagModel> list() {
    final long activeTenantId = requireActiveTenantId();
    final List<TaskTag> groupTags =
        TenantContextHolder.runAsSystem(tagRepository::findAllGroupTags);
    final TagVisibilityPolicy policy = visibilityPolicy.scoped();
    return groupTags.stream()
        .filter(tag -> policy.isSelectable(tag.getTenantId(), activeTenantId))
        .map(catalogService::toModel)
        .toList();
  }

  /**
   * Legt einen Verbund-Tag an. Eigentuemer ist die oberste Mutter des aktiven Mandanten.
   *
   * @param in Eingabe-DTO (Regeln wie im globalen Katalog)
   * @return externe UUID des angelegten Tags
   * @throws BusinessRuleException ohne Verbund-Eigentuemer (HTTP 409)
   * @throws PermissionDeniedException ohne Pflegerecht (HTTP 403)
   * @throws EntityValidationException bei ungueltiger Eingabe (HTTP 400)
   */
  @Transactional
  public UUID create(final TagCreateInput in) {
    final long activeTenantId = requireActiveTenantId();
    final long ownerTenantId =
        visibilityPolicy
            .ownerFor(activeTenantId)
            .orElseThrow(
                () ->
                    new BusinessRuleException(
                        "Verbund-Tag kann nicht angelegt werden: fuer den aktiven Mandanten ist"
                            + " keine oberste Mutter als Eigentuemer ermittelbar."));
    permission.require(ownerTenantId, activeTenantId);

    final TaskTag tag = catalogService.newTag(in);
    tag.setTenantId(ownerTenantId);
    final TaskTag saved = saveAsOwner(tag);
    log.info(
        "GroupTagService.create: Verbund-Tag '{}' (id={}) fuer Eigentuemer {} angelegt.",
        in.name(),
        saved.getUuid(),
        ownerTenantId);
    return saved.getUuid();
  }

  /**
   * Aktualisiert einen Verbund-Tag (PatchValue-Semantik wie im globalen Katalog).
   *
   * @param tagExternalId externe UUID des Tags
   * @param in Patch-Eingabe
   * @throws EntityNotFoundException unbekannt, global, geloescht oder unsichtbar (HTTP 404)
   * @throws PermissionDeniedException ohne Pflegerecht (HTTP 403)
   * @throws EntityValidationException bei ungueltiger Eingabe (HTTP 400)
   */
  @Transactional
  public void update(final UUID tagExternalId, final TagUpdateInput in) {
    final TaskTag tag = loadMaintainable(tagExternalId);
    catalogService.applyUpdate(tag, in);
    saveAsOwner(tag);
    log.info("GroupTagService.update: Verbund-Tag {} aktualisiert.", tagExternalId);
  }

  /**
   * Deaktiviert einen Verbund-Tag ({@code DEACTIVE}); Zuordnungen bleiben erhalten. Idempotent.
   *
   * @param tagExternalId externe UUID des Tags
   * @throws EntityNotFoundException unbekannt, global, geloescht oder unsichtbar (HTTP 404)
   * @throws PermissionDeniedException ohne Pflegerecht (HTTP 403)
   */
  @Transactional
  public void deactivate(final UUID tagExternalId) {
    changeState(tagExternalId, EntityState.DEACTIVE);
  }

  /**
   * Aktiviert einen deaktivierten Verbund-Tag wieder ({@code ACTIVE}). Idempotent.
   *
   * @param tagExternalId externe UUID des Tags
   * @throws EntityNotFoundException unbekannt, global, geloescht oder unsichtbar (HTTP 404)
   * @throws PermissionDeniedException ohne Pflegerecht (HTTP 403)
   */
  @Transactional
  public void activate(final UUID tagExternalId) {
    changeState(tagExternalId, EntityState.ACTIVE);
  }

  /**
   * Loescht einen Verbund-Tag logisch ({@code LOGICALDELETED}), aber nur ohne aktive Zuordnungen
   * (mandantenuebergreifend gezaehlt).
   *
   * <p>Nach der Sicht- und Rechtepruefung sperrt die Methode die Tag-Zeile ({@link
   * TaskTagRepository#lockByIdAcrossOwners}) und zaehlt erst danach. Die Zuordnung eines
   * Verbund-Tags nimmt dieselbe Sperre, bevor sie schreibt; so kann kein Tag geloescht werden, der
   * parallel aktiv zugeordnet wird. Alles Weitere gilt fuer den gesperrten Stand: ist der Tag dort
   * inzwischen geloescht, antwortet die Methode mit 404.
   *
   * @param tagExternalId externe UUID des Tags
   * @throws EntityNotFoundException unbekannt, global, geloescht oder unsichtbar (HTTP 404)
   * @throws PermissionDeniedException ohne Pflegerecht (HTTP 403)
   * @throws BusinessRuleException bei aktiven Zuordnungen (HTTP 409); der Tag bleibt unveraendert
   */
  @Transactional
  public void delete(final UUID tagExternalId) {
    final TaskTag loaded = loadMaintainable(tagExternalId);
    final TaskTag tag =
        TenantContextHolder.runAsSystem(() -> tagRepository.lockByIdAcrossOwners(loaded.getId()))
            .filter(locked -> locked.getEntityState() != EntityState.LOGICALDELETED)
            .orElseThrow(() -> new EntityNotFoundException(NOT_FOUND_MESSAGE));
    final long activeReferences =
        TenantContextHolder.runAsSystem(
            () ->
                tagAssignmentQueryRepository.countActiveAssignmentsByTagIdAcrossTenants(
                    tag.getId()));
    if (activeReferences > 0) {
      log.info(
          "GroupTagService.delete: Verbund-Tag {} nicht geloescht ({} aktive Zuordnung(en)).",
          tagExternalId,
          activeReferences);
      throw new BusinessRuleException(
          "Verbund-Tag kann nicht geloescht werden: noch an "
              + activeReferences
              + " Aufgabe(n) referenziert. Entfernen Sie den Tag zuerst von allen Aufgaben"
              + " oder deaktivieren Sie ihn (POST .../deactivate).");
    }
    tag.setEntityState(EntityState.LOGICALDELETED);
    saveAsOwner(tag);
    log.info("GroupTagService.delete: Verbund-Tag {} logisch geloescht.", tagExternalId);
  }

  // ---- interne Helfer --------------------------------------------------------------------------

  private void changeState(final UUID tagExternalId, final EntityState target) {
    final TaskTag tag = loadMaintainable(tagExternalId);
    tag.setEntityState(target);
    saveAsOwner(tag);
    log.info("GroupTagService: Verbund-Tag {} auf {} gesetzt.", tagExternalId, target);
  }

  /**
   * Laedt einen Verbund-Tag fuer die Pflege: erst Existenz und Sichtbarkeit (404), dann Recht
   * (403).
   */
  private TaskTag loadMaintainable(final UUID tagExternalId) {
    final long activeTenantId = requireActiveTenantId();
    final TaskTag tag =
        TenantContextHolder.runAsSystem(
                () -> tagRepository.findAnyByUuidAcrossOwners(tagExternalId.toString()))
            .orElseThrow(() -> new EntityNotFoundException(NOT_FOUND_MESSAGE));
    final Long owner = tag.getTenantId();
    if (owner == null
        || owner == TagVisibilityPolicy.GLOBAL_OWNER
        || tag.getEntityState() == EntityState.LOGICALDELETED
        || !visibilityPolicy.isSelectable(owner, activeTenantId)) {
      throw new EntityNotFoundException(NOT_FOUND_MESSAGE);
    }
    permission.require(owner, activeTenantId);
    return tag;
  }

  /** Speichert im Kontext des Eigentuemers ({@code TENANT_ID} des Tags). */
  private TaskTag saveAsOwner(final TaskTag tag) {
    final long owner = tag.getTenantId();
    final UUID ownerUuid =
        TenantContextHolder.runAsSystem(() -> firmRepository.findUuidByTenantId(owner))
            .orElseThrow(
                () ->
                    new BusinessRuleException(
                        "Eigentuemer des Verbund-Tags ist keine aktive Firma (ID " + owner + ")."));
    return TenantContextHolder.runWithTenant(
        new TenantInfo(ownerUuid, owner), () -> tagRepository.save(tag));
  }

  private static long requireActiveTenantId() {
    return TenantContextHolder.getTenant()
        .map(TenantInfo::id)
        .orElseThrow(
            () -> new BusinessRuleException("Kein Mandanten-Kontext im aktuellen Thread."));
  }
}
