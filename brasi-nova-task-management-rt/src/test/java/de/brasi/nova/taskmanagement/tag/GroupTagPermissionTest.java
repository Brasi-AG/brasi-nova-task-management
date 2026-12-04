package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.api.security.PermissionEvaluator;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Unit-Tests fuer {@link GroupTagPermission} (gemockt).
 *
 * <p>Beweist: Pflege nur mit exakter Authority {@code task-management:GROUP_TAG_ADMIN} im aktiven
 * Mandanten UND gemeinsamer oberster Mutter mit dem Eigentuemer; sonst {@link
 * PermissionDeniedException} (403).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GroupTagPermissionTest {

  private static final long OWNER_ID = 10L;
  private static final long ACTIVE_ID = 20L;

  @Mock private PermissionEvaluator permissionEvaluator;
  @Mock private TagVisibilityPolicy visibilityPolicy;

  private GroupTagPermission permission;

  @BeforeEach
  void setUp() {
    permission = new GroupTagPermission(permissionEvaluator, visibilityPolicy);
  }

  @Test
  @DisplayName("Recht und gleicher Verbund: erlaubt")
  void grantedInSameGroup() {
    when(permissionEvaluator.hasExactAuthority(TaskManagementPermissions.GROUP_TAG_ADMIN))
        .thenReturn(true);
    when(visibilityPolicy.isSelectable(OWNER_ID, ACTIVE_ID)).thenReturn(true);

    assertThatCode(() -> permission.require(OWNER_ID, ACTIVE_ID)).doesNotThrowAnyException();
    assertThat(permission.isGranted(OWNER_ID, ACTIVE_ID)).isTrue();
  }

  @Test
  @DisplayName("Ohne Recht: 403, Verbund wird nicht befragt")
  void deniedWithoutAuthority() {
    when(permissionEvaluator.hasExactAuthority(TaskManagementPermissions.GROUP_TAG_ADMIN))
        .thenReturn(false);
    when(visibilityPolicy.isSelectable(OWNER_ID, ACTIVE_ID)).thenReturn(true);

    assertThatThrownBy(() -> permission.require(OWNER_ID, ACTIVE_ID))
        .isInstanceOf(PermissionDeniedException.class);
    verify(visibilityPolicy, never()).isSelectable(anyLong(), anyLong());
  }

  @Test
  @DisplayName("Recht, aber fremder Verbund: 403")
  void deniedForForeignGroup() {
    when(permissionEvaluator.hasExactAuthority(TaskManagementPermissions.GROUP_TAG_ADMIN))
        .thenReturn(true);
    when(visibilityPolicy.isSelectable(OWNER_ID, ACTIVE_ID)).thenReturn(false);

    assertThatThrownBy(() -> permission.require(OWNER_ID, ACTIVE_ID))
        .isInstanceOf(PermissionDeniedException.class);
  }

  @Test
  @DisplayName("Globaler Tag (Eigentuemer 0) ist kein Verbund-Tag: 403")
  void deniedForGlobalOwner() {
    when(permissionEvaluator.hasExactAuthority(TaskManagementPermissions.GROUP_TAG_ADMIN))
        .thenReturn(true);
    when(visibilityPolicy.isSelectable(anyLong(), anyLong())).thenReturn(true);

    assertThatThrownBy(() -> permission.require(TagVisibilityPolicy.GLOBAL_OWNER, ACTIVE_ID))
        .isInstanceOf(PermissionDeniedException.class);
  }
}
