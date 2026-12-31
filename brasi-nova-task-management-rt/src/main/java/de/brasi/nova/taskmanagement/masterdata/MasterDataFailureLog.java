package de.brasi.nova.taskmanagement.masterdata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Beschraenkt die Fehlerdiagnose auf Klassennamen, auch entlang verschachtelter Ursachen. */
final class MasterDataFailureLog {
  private MasterDataFailureLog() {}

  static String exceptionTypes(final Throwable failure) {
    final List<String> types = new ArrayList<>();
    final Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
      types.add(cause.getClass().getName());
    }
    return String.join(" -> ", types);
  }
}
