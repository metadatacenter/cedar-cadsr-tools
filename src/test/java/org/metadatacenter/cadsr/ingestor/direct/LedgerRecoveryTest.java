package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.cadsr.ingestor.direct.state.Ledger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LedgerRecoveryTest {
  @Test void resumesAfterEachWriteAndAcrossCheckpointReplacement(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("ledger.json");
    Path journal = dir.resolve("ledger.json.pending");
    var ledger = Ledger.open(file);
    var draft = new Ledger.DomainEntry("1", "1", "abc", "id", "0.0.1", "draft", null);
    var published = new Ledger.DomainEntry("1", "1", "abc", "id", "1.0.0", "published", null);
    ledger.putDomain(draft, "create");
    ledger = Ledger.open(file);
    assertEquals(draft, ledger.domain(draft.key()).orElseThrow());
    ledger.putDomain(published, "publish");
    ledger.checkpoint();
    assertFalse(Files.exists(journal));
    var binding = new Ledger.FieldEntry("2", "1", "field", "1.0.0", "published", "id", "1.0.0",
        null, null, null);
    ledger.putField(binding, "bind");
    byte[] pending = Files.readAllBytes(journal);
    String digest = ledger.stateDigest();
    ledger = Ledger.open(file);
    assertEquals(digest, ledger.stateDigest());
    assertEquals(binding, ledger.field("2", "1").orElseThrow());
    assertEquals(java.util.List.of(published), ledger.series("1"));
    ledger.checkpoint();
    Files.write(journal, pending);
    ledger = Ledger.open(file);
    assertEquals(3, ledger.events().size());
    assertEquals(digest, ledger.stateDigest());
    ledger.checkpoint();
    Files.writeString(journal, "{");
    assertThrows(IOException.class, () -> Ledger.open(file));
    assertTrue(Files.exists(journal));
  }
}
