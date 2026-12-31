package plugin.update;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledNotifierTest {
  @TempDir Path dir;

  private UpdateNotifierMessageResolver.Resolution read(String body) throws Exception {
    Path file = dir.resolve("config.yml");
    Files.writeString(file, body);
    var cfg = new YamlConfiguration();
    cfg.loadFromString(body);
    var result = UpdateNotifierMessageResolver.resolveInstalled(dir,
        cfg.get("updateNotifier.message", null));
    assertEquals(body, Files.readString(file));
    return result;
  }

  @Test void legacyNullIsNotAbsence() throws Exception {
    assertFalse(read("updateNotifier: {message: null}").usable());
    assertEquals("Legacy", read("updateNotifier: {source: ~, message: Legacy}").template());
    assertEquals(UpdateNotifierMessageResolver.DEFAULT_MESSAGE,
        read("updateNotifier: {enabled: true}").template());
  }

  @Test void overrideRemovalAndRecovery() throws Exception {
    Path file = dir.resolve("messages.yml");
    String legacy = "updateNotifier: {message: Legacy}";
    assertEquals("Legacy", read(legacy).template());
    assertTrue(Files.notExists(file));
    Files.writeString(file, "updateNotifier: {message: New}");
    assertEquals("New", read("updateNotifier: {message: null}").template());
    assertEquals("New", read(legacy).template());
    Files.writeString(file, "updateNotifier: {message: []}");
    assertFalse(read(legacy).usable());
    assertEquals("updateNotifier: {message: []}", Files.readString(file));
    Files.delete(file);
    assertEquals("Legacy", read(legacy).template());
  }

  @Test void rollbackPreservesOtherMessagesAndRejectsNullSection() throws Exception {
    Path file = dir.resolve("messages.yml");
    String legacy = "updateNotifier: {message: Legacy}";
    String other = "welcome: Hello\n";
    Files.writeString(file, other + "updateNotifier:\n  message: New\n");
    assertEquals("New", read(legacy).template());
    Files.writeString(file, other + "updateNotifier:\n");
    assertFalse(read(legacy).usable());
    for (String body : java.util.List.of(other, other + "updateNotifier: {}\n",
        other + "updateNotifier:\n  other: keep\n")) {
      Files.writeString(file, body);
      assertEquals("Legacy", read(legacy).template());
      assertEquals(body, Files.readString(file));
    }
  }
}
