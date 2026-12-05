package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskTag;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.tag.model.TagCreateInput;
import de.brasi.nova.taskmanagement.tag.model.TagModel;
import de.brasi.nova.taskmanagement.tag.model.TagUpdateInput;
import io.keel.framework.api.exception.BusinessRuleException;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.service.model.PatchValue;
import io.keel.framework.api.validation.EntityValidationException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Unit-Tests fuer {@link GroupTagService} (gemockt, kein DB-Zugriff; Intake #153, Thema 4).
 *
 * <p>Beweist: Anlage unter dem Eigentuemer (oberste Mutter), 409 ohne Eigentuemer, 403 ohne Recht,
 * 404 fuer fremde, globale und logisch geloeschte Tags (vor der Rechtepruefung), 409 beim Loeschen
 * mit Zuordnungen sowie Deaktivieren und Aktivieren.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GroupTagServiceTest {

  private static final long ACTIVE_FIRM_ID = 1000000500L;
  private static final UUID ACTIVE_FIRM_UUID = UUID.randomUUID();
  private static final long OWNER_ID = 1000000400L;
  private static final UUID OWNER_UUID = UUID.randomUUID();
  private static final long FOREIGN_OWNER_ID = 1000000900L;

  @Mock private TaskTagRepository tagRepository;
  @Mock private TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  @Mock private DictionaryCodeResolver resolver;
  @Mock private TagVisibilityPolicy visibilityPolicy;
  @Mock private GroupTagPermission permission;
  @Mock private FirmReadRepository firmRepository;

  private GroupTagService service;

  @BeforeEach
  void setUp() {
    final TagCatalogService catalogService =
        new TagCatalogService(
            tagRepository, tagAssignmentQueryRepository, resolver, visibilityPolicy);
    service =
        new GroupTagService(
            tagRepository,
            tagAssignmentQueryRepository,
            catalogService,
            visibilityPolicy,
            permission,
            firmRepository);

    when(visibilityPolicy.scoped()).thenReturn(visibilityPolicy);
    when(visibilityPolicy.ownerFor(ACTIVE_FIRM_ID)).thenReturn(Optional.of(OWNER_ID));
    when(visibilityPolicy.isSelectable(OWNER_ID, ACTIVE_FIRM_ID)).thenReturn(true);
    when(visibilityPolicy.isSelectable(FOREIGN_OWNER_ID, ACTIVE_FIRM_ID)).thenReturn(false);
    when(firmRepository.findUuidByTenantId(OWNER_ID)).thenReturn(Optional.of(OWNER_UUID));
    when(tagRepository.save(any(TaskTag.class))).thenAnswer(inv -> inv.getArgument(0));
  }

  private static <T> T asActiveFirm(final Supplier<T> action) {
    return TenantContextHolder.runWithTenant(
        new TenantInfo(ACTIVE_FIRM_UUID, ACTIVE_FIRM_ID), action);
  }

  private static void asActiveFirm(final Runnable action) {
    asActiveFirm(
        () -> {
          action.run();
          return null;
        });
  }

  private TaskTag storedTag(final long owner, final EntityState state) {
    final TaskTag tag = new TaskTag();
    tag.setUuid(UUID.randomUUID());
    tag.setId(1000003000L);
    tag.setEntryValue("Verbund");
    tag.setTenantId(owner);
    tag.setEntityState(state);
    when(tagRepository.findAnyByUuidAcrossOwners(tag.getUuid().toString()))
        .thenReturn(Optional.of(tag));
    when(tagRepository.lockByIdAcrossOwners(tag.getId())).thenReturn(Optional.of(tag));
    return tag;
  }

  // ---- create ---------------------------------------------------------------------------------

  @Test
  @DisplayName("create_mit_eigentuemer: Tag gehoert der obersten Mutter, Speichern als Eigentuemer")
  void create_mit_eigentuemer() {
    final UUID newUuid = UUID.randomUUID();
    when(tagRepository.save(any(TaskTag.class)))
        .thenAnswer(
            inv -> {
              final TaskTag t = inv.getArgument(0);
              assertThat(TenantContextHolder.getTenant().map(TenantInfo::id))
                  .as("Speichern im Kontext des Eigentuemers")
                  .contains(OWNER_ID);
              t.setUuid(newUuid);
              return t;
            });

    final UUID result = asActiveFirm(() -> service.create(new TagCreateInput("Bau", null, null)));

    assertThat(result).isEqualTo(newUuid);
    final ArgumentCaptor<TaskTag> captor = ArgumentCaptor.forClass(TaskTag.class);
    verify(tagRepository).save(captor.capture());
    assertThat(captor.getValue().getTenantId()).isEqualTo(OWNER_ID);
    assertThat(captor.getValue().getEntryValue()).isEqualTo("Bau");
    verify(permission).require(OWNER_ID, ACTIVE_FIRM_ID);
  }

  @Test
  @DisplayName("create_ohne_eigentuemer_409: kein Verbund -> 409, nichts gespeichert")
  void create_ohne_eigentuemer_409() {
    when(visibilityPolicy.ownerFor(ACTIVE_FIRM_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () -> asActiveFirm(() -> service.create(new TagCreateInput("Bau", null, null))))
        .isInstanceOf(BusinessRuleException.class);
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("create_ohne_recht_403: PermissionDeniedException, nichts gespeichert")
  void create_ohne_recht_403() {
    doThrow(new PermissionDeniedException("GROUP_TAG_ADMIN", "nein"))
        .when(permission)
        .require(OWNER_ID, ACTIVE_FIRM_ID);

    assertThatThrownBy(
            () -> asActiveFirm(() -> service.create(new TagCreateInput("Bau", null, null))))
        .isInstanceOf(PermissionDeniedException.class);
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("create_leerer_name_400: Pruefung des globalen Katalogs greift")
  void create_leerer_name_400() {
    assertThatThrownBy(
            () -> asActiveFirm(() -> service.create(new TagCreateInput(" ", null, null))))
        .isInstanceOf(EntityValidationException.class);
    verify(tagRepository, never()).save(any());
  }

  // ---- list -----------------------------------------------------------------------------------

  @Test
  @DisplayName("list_nur_sichtbare_inkl_deaktivierte: fremder Verbund fehlt")
  void list_nur_sichtbare_inkl_deaktivierte() {
    final TaskTag active = storedTag(OWNER_ID, EntityState.ACTIVE);
    final TaskTag retired = storedTag(OWNER_ID, EntityState.DEACTIVE);
    final TaskTag foreign = storedTag(FOREIGN_OWNER_ID, EntityState.ACTIVE);
    when(tagRepository.findAllGroupTags()).thenReturn(List.of(active, retired, foreign));

    final List<TagModel> models = asActiveFirm(() -> service.list());

    assertThat(models)
        .extracting(TagModel::id)
        .containsExactly(active.getUuid(), retired.getUuid());
  }

  // ---- Einzelzugriff: 404 vor 403 -------------------------------------------------------------

  @Test
  @DisplayName("update_fremder_verbund_404: unsichtbarer Verbund-Tag -> 404 ohne Rechtepruefung")
  void update_fremder_verbund_404() {
    final TaskTag tag = storedTag(FOREIGN_OWNER_ID, EntityState.ACTIVE);

    assertThatThrownBy(
            () ->
                asActiveFirm(
                    () ->
                        service.update(
                            tag.getUuid(),
                            new TagUpdateInput(
                                PatchValue.of("Neu"), PatchValue.absent(), PatchValue.absent()))))
        .isInstanceOf(EntityNotFoundException.class);
    verify(permission, never()).require(anyLong(), anyLong());
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("deactivate_logisch_geloescht_404: LOGICALDELETED -> 404")
  void deactivate_logisch_geloescht_404() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.LOGICALDELETED);

    assertThatThrownBy(() -> asActiveFirm(() -> service.deactivate(tag.getUuid())))
        .isInstanceOf(EntityNotFoundException.class);
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("deactivate_globaler_tag_404: TENANT_ID=0 ist kein Verbund-Tag -> 404")
  void deactivate_globaler_tag_404() {
    final TaskTag tag = storedTag(0L, EntityState.ACTIVE);

    assertThatThrownBy(() -> asActiveFirm(() -> service.deactivate(tag.getUuid())))
        .isInstanceOf(EntityNotFoundException.class);
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("deactivate_unbekannt_404: unbekannte UUID -> 404")
  void deactivate_unbekannt_404() {
    final UUID unknown = UUID.randomUUID();
    when(tagRepository.findAnyByUuidAcrossOwners(unknown.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> asActiveFirm(() -> service.deactivate(unknown)))
        .isInstanceOf(EntityNotFoundException.class);
  }

  @Test
  @DisplayName("deactivate_ohne_recht_403: sichtbarer Tag, aber ohne Recht -> 403")
  void deactivate_ohne_recht_403() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    doThrow(new PermissionDeniedException("GROUP_TAG_ADMIN", "nein"))
        .when(permission)
        .require(OWNER_ID, ACTIVE_FIRM_ID);

    assertThatThrownBy(() -> asActiveFirm(() -> service.deactivate(tag.getUuid())))
        .isInstanceOf(PermissionDeniedException.class);
    assertThat(tag.getEntityState()).isEqualTo(EntityState.ACTIVE);
    verify(tagRepository, never()).save(any());
  }

  // ---- Lebenszyklus ---------------------------------------------------------------------------

  @Test
  @DisplayName("update_setzt_namen: Patch wird unter dem Eigentuemer gespeichert")
  void update_setzt_namen() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);

    asActiveFirm(
        () ->
            service.update(
                tag.getUuid(),
                new TagUpdateInput(
                    PatchValue.of("Neu"), PatchValue.absent(), PatchValue.absent())));

    assertThat(tag.getEntryValue()).isEqualTo("Neu");
    verify(tagRepository).save(tag);
  }

  @Test
  @DisplayName("deactivate_und_activate: DEACTIVE und wieder ACTIVE")
  void deactivate_und_activate() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);

    asActiveFirm(() -> service.deactivate(tag.getUuid()));
    assertThat(tag.getEntityState()).isEqualTo(EntityState.DEACTIVE);

    asActiveFirm(() -> service.activate(tag.getUuid()));
    assertThat(tag.getEntityState()).isEqualTo(EntityState.ACTIVE);
  }

  @Test
  @DisplayName("delete_mit_zuordnung_409: aktive Zuordnungen -> 409, Tag bleibt unveraendert")
  void delete_mit_zuordnung_409() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    when(tagAssignmentQueryRepository.countActiveAssignmentsByTagIdAcrossTenants(tag.getId()))
        .thenReturn(2L);

    assertThatThrownBy(() -> asActiveFirm(() -> service.delete(tag.getUuid())))
        .isInstanceOf(BusinessRuleException.class)
        .hasMessageContaining("2");
    assertThat(tag.getEntityState()).isEqualTo(EntityState.ACTIVE);
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("delete_ohne_zuordnung: LOGICALDELETED")
  void delete_ohne_zuordnung() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.DEACTIVE);
    when(tagAssignmentQueryRepository.countActiveAssignmentsByTagIdAcrossTenants(tag.getId()))
        .thenReturn(0L);

    asActiveFirm(() -> service.delete(tag.getUuid()));

    assertThat(tag.getEntityState()).isEqualTo(EntityState.LOGICALDELETED);
    verify(tagRepository).save(tag);
  }

  @Test
  @DisplayName("delete_sperrt_vor_dem_zaehlen: Tag-Zeile gesperrt, dann Zuordnungen gezaehlt")
  void delete_sperrt_vor_dem_zaehlen() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    when(tagAssignmentQueryRepository.countActiveAssignmentsByTagIdAcrossTenants(tag.getId()))
        .thenReturn(0L);

    asActiveFirm(() -> service.delete(tag.getUuid()));

    final InOrder order = inOrder(tagRepository, tagAssignmentQueryRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(tag.getId());
    order
        .verify(tagAssignmentQueryRepository)
        .countActiveAssignmentsByTagIdAcrossTenants(tag.getId());
    order.verify(tagRepository).save(tag);
  }

  @Test
  @DisplayName("delete_409_sperrt_trotzdem: Sperre vor dem Zaehlen auch im 409-Fall")
  void delete_409_sperrt_trotzdem() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    when(tagAssignmentQueryRepository.countActiveAssignmentsByTagIdAcrossTenants(tag.getId()))
        .thenReturn(1L);

    assertThatThrownBy(() -> asActiveFirm(() -> service.delete(tag.getUuid())))
        .isInstanceOf(BusinessRuleException.class);

    final InOrder order = inOrder(tagRepository, tagAssignmentQueryRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(tag.getId());
    order
        .verify(tagAssignmentQueryRepository)
        .countActiveAssignmentsByTagIdAcrossTenants(tag.getId());
  }

  @Test
  @DisplayName("delete_gesperrter_stand_geloescht_404: parallel geloescht -> 404, kein save")
  void delete_gesperrter_stand_geloescht_404() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    final TaskTag lockedDeleted = new TaskTag();
    lockedDeleted.setId(tag.getId());
    lockedDeleted.setUuid(tag.getUuid());
    lockedDeleted.setTenantId(OWNER_ID);
    lockedDeleted.setEntityState(EntityState.LOGICALDELETED);
    when(tagRepository.lockByIdAcrossOwners(tag.getId())).thenReturn(Optional.of(lockedDeleted));

    assertThatThrownBy(() -> asActiveFirm(() -> service.delete(tag.getUuid())))
        .isInstanceOf(EntityNotFoundException.class);
    verify(tagAssignmentQueryRepository, never())
        .countActiveAssignmentsByTagIdAcrossTenants(anyLong());
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("delete_gesperrter_stand_leer_404: Zeile beim Sperren nicht mehr da -> 404")
  void delete_gesperrter_stand_leer_404() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    when(tagRepository.lockByIdAcrossOwners(tag.getId())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> asActiveFirm(() -> service.delete(tag.getUuid())))
        .isInstanceOf(EntityNotFoundException.class);
    verify(tagAssignmentQueryRepository, never())
        .countActiveAssignmentsByTagIdAcrossTenants(anyLong());
    verify(tagRepository, never()).save(any());
  }

  @Test
  @DisplayName("delete_ohne_recht_sperrt_nicht: 403 vor der Sperre")
  void delete_ohne_recht_sperrt_nicht() {
    final TaskTag tag = storedTag(OWNER_ID, EntityState.ACTIVE);
    doThrow(new PermissionDeniedException("GROUP_TAG_ADMIN", "nein"))
        .when(permission)
        .require(OWNER_ID, ACTIVE_FIRM_ID);

    assertThatThrownBy(() -> asActiveFirm(() -> service.delete(tag.getUuid())))
        .isInstanceOf(PermissionDeniedException.class);
    verify(tagRepository, never()).lockByIdAcrossOwners(anyLong());
  }
}
