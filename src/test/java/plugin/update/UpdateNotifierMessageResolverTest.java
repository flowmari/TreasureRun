package plugin.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateNotifierMessageResolverTest {
  @TempDir Path folder;
  private static final String OLD = "&aLegacy %current_version%";

  @Test
  void missingMessagesFileRetainsLegacyConfigValue() {
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertTrue(result.usable());
    assertEquals(OLD, result.template());
    assertFalse(Files.exists(folder.resolve("messages.yml")));
  }

  @Test
  void unrelatedExistingMessagesFileKeepsLegacyTextUnchanged() throws Exception {
    Path file = folder.resolve("messages.yml");
    String input = "other: '&bHello'\n";
    Files.writeString(file, input);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertTrue(result.usable());
    assertEquals(OLD, result.template());
    assertEquals(input, Files.readString(file));
  }

  @Test
  void explicitMessagesYamlHasPriorityWithoutModifyingEitherFile() throws Exception {
    Path file = folder.resolve("messages.yml");
    String text = "updateNotifier:\n  message: '&bNew %new_version% %link%'\n";
    Files.writeString(file, text);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertTrue(result.usable());
    assertEquals("&bNew %new_version% %link%", result.template());
    assertEquals("messages.yml", result.source());
    assertEquals(text, Files.readString(file));
  }

  @Test
  void invalidYamlFailsClosedInsteadOfUsingLegacy() throws Exception {
    Files.writeString(folder.resolve("messages.yml"),
        "updateNotifier: [unterminated\n");
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertFalse(result.usable());
  }

  @Test
  void incorrectTypeFailsClosed() throws Exception {
    Files.writeString(folder.resolve("messages.yml"),
        "updateNotifier:\n  message: [not, a, string]\n");
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void emptyMessageFailsClosed() throws Exception {
    Files.writeString(folder.resolve("messages.yml"),
        "updateNotifier:\n  message: '   '\n");
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void invalidUtf8FailsClosed() throws Exception {
    Files.write(folder.resolve("messages.yml"), new byte[] {(byte) 0xC3, (byte) 0x28});
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void reloadReadsUpdatedFileRatherThanOldSnapshot() throws Exception {
    Path file = folder.resolve("messages.yml");
    Files.writeString(file, "updateNotifier:\n  message: 'A'\n");
    assertEquals("A", UpdateNotifierMessageResolver.resolve(folder, OLD).template());
    Files.writeString(file, "updateNotifier:\n  message: 'B'\n");
    assertEquals("B", UpdateNotifierMessageResolver.resolve(folder, OLD).template());
  }

  @Test
  void scalarUpdateNotifierSectionFailsClosedInsteadOfLegacyFallback() throws Exception {
    Files.writeString(folder.resolve("messages.yml"), "updateNotifier: invalid\n");
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertFalse(result.usable());
    assertEquals("messages.yml", result.source());
  }

  @Test
  void listUpdateNotifierSectionFailsClosedInsteadOfLegacyFallback() throws Exception {
    Files.writeString(folder.resolve("messages.yml"), "updateNotifier: [broken]\n");
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void explicitlyNullMessageFailsClosedInsteadOfLegacyFallback() throws Exception {
    Files.writeString(folder.resolve("messages.yml"),
        "updateNotifier:\n  message: null\n");
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void validSectionWithoutMessageStillPreservesLegacyFallback() throws Exception {
    Files.writeString(folder.resolve("messages.yml"),
        "updateNotifier:\n  futureSetting: enabled\n");
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertTrue(result.usable());
    assertEquals(OLD, result.template());
  }

  @Test
  void recursiveCollectionKeyFailsClosedWithoutCrashingThePlugin() throws Exception {
    Path file = folder.resolve("messages.yml");
    String input = "updateNotifier:\n  message:\n    ? [&a [*a]]\n    : bad\n";
    Files.writeString(file, input);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertFalse(result.usable());
    assertEquals("messages.yml", result.source());
    assertEquals(input, Files.readString(file));
  }

  @Test
  void nonScalarYamlMappingKeyIsRejectedBeforeHashing() throws Exception {
    Path file = folder.resolve("messages.yml");
    String input = "? [first, second]\n: value\nupdateNotifier: {message: hello}\n";
    Files.writeString(file, input);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertFalse(result.usable());
    assertEquals("messages.yml", result.source());
    assertEquals(input, Files.readString(file));
  }

  @Test
  void acyclicSharedAliasesUsedAsMappingKeysAreRejected() throws Exception {
    Path file = folder.resolve("messages.yml");
    StringBuilder yaml = new StringBuilder("a0: &a0 [first, second]\n");
    for (int n = 1; n <= 9; n++) {
      yaml.append("a").append(n).append(": &a").append(n)
          .append(" [*a").append(n - 1).append(", *a")
          .append(n - 1).append("]\n");
    }
    yaml.append("? [*a9, *a9]\n: value\nupdateNotifier: {message: hi}\n");
    String input = yaml.toString();
    Files.writeString(file, input);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertFalse(result.usable());
    assertEquals("messages.yml", result.source());
    assertEquals(input, Files.readString(file));
  }

  @Test
  void emptyDocumentWithInlineCommentPreservesOldCustomMessage() throws Exception {
    Path file = folder.resolve("messages.yml");
    String input = "--- # notes\n# No override yet\n";
    Files.writeString(file, input);
    var result = UpdateNotifierMessageResolver.resolve(folder, OLD);
    assertTrue(result.usable());
    assertEquals(OLD, result.template());
    assertEquals("config.yml", result.source());
    assertEquals(input, Files.readString(file));
  }

  @Test
  void explicitNullDocumentIsNotMistakenForAbsentConfiguration() throws Exception {
    Files.writeString(folder.resolve("messages.yml"), "null\n");
    assertFalse(UpdateNotifierMessageResolver.resolve(folder, OLD).usable());
  }

  @Test
  void nullLegacyValueFallsBackToBuiltInMessage() {
    var result = UpdateNotifierMessageResolver.resolve(folder, null);
    assertTrue(result.usable());
    assertEquals(UpdateNotifierMessageResolver.DEFAULT_MESSAGE, result.template());
  }
}
