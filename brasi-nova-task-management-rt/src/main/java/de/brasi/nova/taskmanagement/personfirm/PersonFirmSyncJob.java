package de.brasi.nova.taskmanagement.personfirm;

import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.security.liveauthz.EffectivePermissions;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Regelmaessiger Abruf, ohne Broker; ein Fehler je Person beendet den Lauf nicht. */
@Component
@ConditionalOnProperty(
    prefix = PersonFirmSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class PersonFirmSyncJob {
  private static final Logger log = LoggerFactory.getLogger(PersonFirmSyncJob.class);
  private final PersonFirmClient client;
  private final PersonFirmWriter writer;
  private final TaskPersonFirmRepository pairs;
  private final ZoneId zone;

  public PersonFirmSyncJob(
      final PersonFirmClient client,
      final PersonFirmWriter writer,
      final TaskPersonFirmRepository pairs,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String zone) {
    this.client = client;
    this.writer = writer;
    this.pairs = pairs;
    this.zone = ZoneId.of(zone);
  }

  @Scheduled(fixedDelayString = "${task-management.person-firm-sync.interval:10m}")
  public void run() {
    final Totals totals = new Totals();
    final Set<UUID> seen = new HashSet<>();
    final LocalDateTime fetchedAt = LocalDateTime.now(zone);
    try {
      boolean complete = false;
      for (int page = 0; ; page++) {
        final List<EffectivePermissions> response;
        try {
          response = client.fetchPage(page);
        } catch (final RuntimeException failure) {
          failed(totals, failure);
          break;
        }
        if (response.isEmpty()) {
          complete = true;
          break;
        }
        boolean newPerson = false;
        for (final EffectivePermissions person : response) {
          totals.read++;
          if (person == null
              || person.userExternalId() == null
              || !seen.add(person.userExternalId())) {
            failed(totals, new PersonFirmFetchException());
            continue;
          }
          newPerson = true;
          try {
            totals.add(
                writer.apply(person.userExternalId(), PersonFirmRule.firms(person), fetchedAt));
          } catch (final RuntimeException failure) {
            failed(totals, failure);
          }
        }
        // Wiederholte Seiten ohne neue Person duerfen weder endlos laufen noch Entzuege ausloesen.
        if (!newPerson) break;
      }
      if (complete) {
        final List<UUID> known = TenantContextHolder.runAsSystem(pairs::findActivePersonRefs);
        for (final UUID person : known) {
          if (seen.contains(person)) continue;
          try {
            final var response = client.fetchPerson(person);
            totals.read++;
            totals.add(
                writer.apply(
                    person, response.map(PersonFirmRule::firms).orElse(Set.of()), fetchedAt));
          } catch (final RuntimeException failure) {
            failed(totals, failure);
          }
        }
      }
    } catch (final RuntimeException failure) {
      failed(totals, failure);
    } finally {
      log.info(
          "Personen-Firmen-Abgleich: gelesen={}, gesetzt={}, entzogen={}, uebersprungen={}, Fehler={}.",
          totals.read,
          totals.set,
          totals.revoked,
          totals.skipped,
          totals.errors);
    }
  }

  private static void failed(final Totals totals, final RuntimeException failure) {
    totals.errors++;
    if (failure instanceof PersonFirmFetchException fetch) {
      log.warn(
          "Personen-Firmen-Abgleich wird fortgesetzt; Fehlerart: {}, HTTP-Status: {}.",
          fetch.kind(),
          fetch.httpStatus() == null ? "-" : fetch.httpStatus());
    } else {
      log.warn(
          "Personen-Firmen-Abgleich wird fortgesetzt; Ausnahmeklasse: {}.",
          failure.getClass().getName());
    }
  }

  private static final class Totals {
    private int read;
    private int set;
    private int revoked;
    private int skipped;
    private int errors;

    void add(final PersonFirmWriter.Counts counts) {
      set += counts.set();
      revoked += counts.revoked();
      skipped += counts.skipped();
    }
  }
}
