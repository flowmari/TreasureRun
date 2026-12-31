package plugin.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.Map;
import java.util.Collections;
import java.util.IdentityHashMap;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/** Strict, read-only messages.yml resolver. Does not create or rewrite config. */
public final class UpdateNotifierMessageResolver {
  public static final String DEFAULT_MESSAGE =
      "&e[TreasureRun] Update available: "
          + "%current_version% -> %new_version% %link%";
  private static final int MAX_YAML_BYTES = 8 * 1024 * 1024;
  private static final String MESSAGE_PATH = "updateNotifier.message";

  private UpdateNotifierMessageResolver() {}

  public record Resolution(String template, String source, String error) {
    public boolean usable() { return error == null; }
  }

  // Bukkit can erase explicitly null keys. Inspect the raw mapping on enable/reload
  // only, without constructing arbitrary objects or changing the legacy file.
  public static Resolution resolveInstalled(Path folder, Object legacyTemplate) {
    Resolution selected = resolve(folder, legacyTemplate);
    if (!selected.usable()) return selected;
    Path config = folder.resolve("config.yml");
    try {
      if (Files.notExists(config, LinkOption.NOFOLLOW_LINKS)) return selected;
      if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS))
        return new Resolution(null, "config.yml", "Cannot inspect config.yml");
      Node root = new Yaml(new SafeConstructor(new LoaderOptions()))
          .compose(new StringReader(readUtf8Bounded(config)));
      Node section = child(root, "updateNotifier");
      if (!"messages.yml".equals(selected.source())) {
        Node value = child(section, "message");
        if (value != null && !Tag.STR.equals(value.getTag()))
          return new Resolution(null, "config.yml", "Invalid legacy updateNotifier.message");
      }
      return selected;
    } catch (IOException | RuntimeException | StackOverflowError ex) {
      return new Resolution(null, "config.yml", "Cannot read notifier settings safely");
    }
  }

  private static Node child(Node parent, String key) {
    if (parent == null) return null;
    if (!(parent instanceof MappingNode map)) throw new IllegalArgumentException();
    Node result = null;
    for (NodeTuple pair : map.getValue()) {
      if (pair.getKeyNode() instanceof ScalarNode name && key.equals(name.getValue())) {
        if (result != null) throw new IllegalArgumentException("Duplicate notifier key");
        result = pair.getValueNode();
      }
    }
    return result;
  }

  public static Resolution resolve(Path dataFolder, String legacyTemplate) {
    return resolve(dataFolder, (Object) legacyTemplate);
  }

  public static Resolution resolve(Path dataFolder, Object legacyTemplate) {
    Resolution fallback = legacyTemplate == null
        ? new Resolution(DEFAULT_MESSAGE, "config.yml", null)
        : legacyTemplate instanceof String text && !text.isBlank()
            ? new Resolution(text, "config.yml", null)
            : new Resolution(null, "config.yml", "config.yml updateNotifier.message must be a nonblank string");
    Path file = dataFolder.resolve("messages.yml");
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      return fallback;
    }
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return invalid("Cannot inspect messages.yml");
    }
    try {
      // NOFOLLOW_LINKS is applied to the actual open, not just a precheck.
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        return invalid("messages.yml must be a regular file");
      }
      String yamlText = readUtf8Bounded(file);
      // Compose without constructing Java collection keys. SnakeYAML 2.0's
      // SafeConstructor can otherwise hash a recursive collection used as a key.
      LoaderOptions options = new LoaderOptions();
      options.setAllowDuplicateKeys(false);
      Yaml yaml = new Yaml(new SafeConstructor(options));
      Node rootNode;
      Object document;
      try {
        rootNode = yaml.compose(new StringReader(yamlText));
        // A syntactically empty document may contain directives and inline
        // comments (for example "--- # notes"). It has no explicit value.
        if (rootNode == null || isImplicitEmptyDocument(rootNode, yamlText)) {
          return fallback;
        }
        rejectCyclicNodes(rootNode,
            Collections.newSetFromMap(new IdentityHashMap<>()),
            Collections.newSetFromMap(new IdentityHashMap<>()));
        document = yaml.load(yamlText);
      } catch (StackOverflowError parserRecursion) {
        // Constrain this Error handler to parsing untrusted YAML only.
        // Do not turn unrelated VM Errors into successful configuration.
        return invalid("messages.yml has unsupported recursive YAML data");
      }
      if (document == null) {
        // Explicit null ("null", "~", "!!null") is not an absent override.
        return invalid("messages.yml root must be a YAML mapping");
      }
      if (!(document instanceof Map<?, ?> root)) {
        return invalid("messages.yml root must be a YAML mapping");
      }
      if (!root.containsKey("updateNotifier")) {
        return fallback;
      }
      Object parent = root.get("updateNotifier");
      if (!(parent instanceof Map<?, ?> notifier)) {
        return invalid("updateNotifier must be a YAML mapping");
      }
      if (!notifier.containsKey("message")) {
        return fallback;
      }
      Object value = notifier.get("message");
      if (!(value instanceof String message) || message.isBlank()) {
        return invalid("updateNotifier.message must be a nonblank string");
      }
      return new Resolution(message, "messages.yml", null);
    } catch (IOException | RuntimeException ex) {
      return invalid("messages.yml could not be parsed safely ("
          + ex.getClass().getSimpleName() + ")");
    }
  }

  private static boolean isImplicitEmptyDocument(Node node, String yamlText) {
    if (!(node instanceof ScalarNode scalar)) return false;
    // Distinguish a truly implicit empty document from an explicit !!null.
    // SnakeYAML 2.0 ScalarNode has isPlain(), but no isResolved() API.
    if (!Tag.NULL.equals(scalar.getTag()) || !scalar.getValue().isEmpty()
        || !scalar.isPlain()) return false;
    LoaderOptions inspectionOptions = new LoaderOptions();
    inspectionOptions.setAllowDuplicateKeys(false);
    Yaml inspectionYaml = new Yaml(new SafeConstructor(inspectionOptions));
    for (Event event : inspectionYaml.parse(new StringReader(yamlText))) {
      if (event instanceof ScalarEvent scalarEvent) {
        return scalarEvent.getTag() == null
            && scalarEvent.getValue().isEmpty() && scalarEvent.isPlain();
      }
    }
    return false;
  }

  private static void rejectCyclicNodes(Node node, Set<Node> visiting,
      Set<Node> validated) {
    if (validated.contains(node)) return;
    if (!visiting.add(node)) {
      throw new IllegalArgumentException("Recursive YAML collection is not supported");
    }
    if (node instanceof MappingNode mapping) {
      for (NodeTuple entry : mapping.getValue()) {
        // The notification schema does not need collection-valued keys.
        // Reject them BEFORE SafeConstructor builds HashMaps, which could
        // recursively hash an acyclic alias DAG with exponential work.
        if (!(entry.getKeyNode() instanceof ScalarNode)) {
          throw new IllegalArgumentException(
              "messages.yml mapping keys must be YAML scalars");
        }
        rejectCyclicNodes(entry.getKeyNode(), visiting, validated);
        rejectCyclicNodes(entry.getValueNode(), visiting, validated);
      }
    } else if (node instanceof SequenceNode sequence) {
      for (Node child : sequence.getValue()) {
        rejectCyclicNodes(child, visiting, validated);
      }
    }
    visiting.remove(node);
    validated.add(node);
  }

  private static String readUtf8Bounded(Path file) throws IOException {
    try (SeekableByteChannel channel = Files.newByteChannel(
        file, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      ByteBuffer buffer = ByteBuffer.allocate(8192);
      while (true) {
        buffer.clear();
        int count = channel.read(buffer);
        if (count < 0) break;
        if (count == 0) {
          throw new IOException("No progress reading messages.yml");
        }
        if ((long) bytes.size() + count > MAX_YAML_BYTES) {
          throw new IOException("messages.yml exceeds maximum accepted size");
        }
        bytes.write(buffer.array(), 0, count);
      }
      return StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    }
  }

  private static Resolution invalid(String error) {
    return new Resolution(null, "messages.yml", error);
  }
}
