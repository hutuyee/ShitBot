package haaa.shitbot.core.config;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

/** Restores bundled configuration files and persists missing YAML defaults. */
public final class ConfigResources {
    private static final Object CONFIG_WRITE_LOCK = new Object();
    private final Path directory;
    private final Function<String, InputStream> resources;
    private final ConfigBackups backups;
    private final String pluginVersion;
    private boolean versionPrepared;

    public ConfigResources(Path directory, Function<String, InputStream> resources) {
        this(directory, resources, Logger.getLogger(ConfigResources.class.getName())::info);
    }

    public ConfigResources(Path directory, Function<String, InputStream> resources, Consumer<String> logger) {
        this(directory, resources, logger, "");
    }

    public ConfigResources(Path directory, Function<String, InputStream> resources,
                           Consumer<String> logger, String pluginVersion) {
        this.directory = directory.toAbsolutePath().normalize();
        this.resources = resources;
        this.backups = new ConfigBackups(this.directory, logger);
        this.pluginVersion = pluginVersion;
    }

    /** Platform-specific legacy migrations must preserve the file before saving it. */
    public void backup(Path file) throws IOException {
        prepareVersion();
        backups.beforeWrite(file);
    }

    private synchronized void prepareVersion() throws IOException {
        if (!versionPrepared) {
            backups.beforeVersion(pluginVersion);
            versionPrepared = true;
        }
    }

    /** Restores missing/empty files, leaving nonempty legacy files ready for migration. */
    public Path ensure(String resource) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) { return ensureLocked(resource); }
    }

    private Path ensureLocked(String resource) throws IOException {
        prepareVersion();
        Path file = resolve(resource);
        if (!Files.exists(file)) {
            writeAtomically(file, defaults(resource));
        } else if (readMapping(Files.readAllBytes(file), file.toString()).getValue().isEmpty()) {
            return complete(resource);
        }
        return file;
    }

    public Path complete(String resource) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) { return completeLocked(resource); }
    }

    private Path completeLocked(String resource) throws IOException {
        prepareVersion();
        Path file = resolve(resource);
        byte[] defaults = defaults(resource);
        MappingNode fallback = readMapping(defaults, "defaults for " + resource);
        if (!Files.exists(file)) {
            writeAtomically(file, defaults);
            return file;
        }
        byte[] contents = Files.readAllBytes(file);
        MappingNode current = readMapping(contents, file.toString());
        if (merge(current, fallback)) {
            writeMapping(file, current, contents);
        }
        return file;
    }

    /** Reads the latest persisted list, including approvals saved while a runtime was loading. */
    public List<String> readAllowedGroupIds(String platform, String appId) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            return groupIds(Files.readAllBytes(resolve("config.yml")), platform, appId);
        }
    }

    /** Adds one literal group ID without losing comments, custom settings, aliases or existing IDs. */
    public boolean addAllowedGroup(String platform, String groupId, String appId) throws IOException {
        synchronized (CONFIG_WRITE_LOCK) {
            Path file = resolve("config.yml");
            byte[] contents = Files.readAllBytes(file);
            String id = canonicalGroupId(platform, groupId);
            if (groupIds(contents, platform, appId).contains(id)) return false;
            MappingNode root = readMapping(contents, file.toString());
            String listKey = groupListKey(platform);
            Node inheritedSection = field(root, platform);
            if (inheritedSection != null && !Tag.NULL.equals(inheritedSection.getTag())
                    && !(inheritedSection instanceof MappingNode)) throw new IOException("Bot section must be a mapping");
            MappingNode section = inheritedSection instanceof MappingNode
                    ? new MappingNode(Tag.MAP, new ArrayList<NodeTuple>(((MappingNode) inheritedSection).getValue()), DumperOptions.FlowStyle.BLOCK)
                    : new MappingNode(Tag.MAP, new ArrayList<NodeTuple>(), DumperOptions.FlowStyle.BLOCK);
            if (inheritedSection != null) copyComments(inheritedSection, section);
            Node inheritedList = field(section, listKey);
            if (inheritedList != null && !Tag.NULL.equals(inheritedList.getTag())
                    && !(inheritedList instanceof SequenceNode)) throw new IOException("Group allowlist must be a sequence");
            List<Node> values = inheritedList instanceof SequenceNode
                    ? new ArrayList<Node>(((SequenceNode) inheritedList).getValue()) : new ArrayList<Node>();
            values.add(new ScalarNode("onebot".equals(platform) ? Tag.INT : Tag.STR, id, null, null,
                    "onebot".equals(platform) ? DumperOptions.ScalarStyle.PLAIN : DumperOptions.ScalarStyle.DOUBLE_QUOTED));
            SequenceNode list = new SequenceNode(Tag.SEQ, values, DumperOptions.FlowStyle.BLOCK);
            if (inheritedList != null) copyComments(inheritedList, list);
            putField(section, listKey, list);
            // Copy and override the section/list instead of modifying a shared YAML anchor.
            putField(root, platform, section);
            if (!java.util.Arrays.equals(contents, Files.readAllBytes(file))) {
                throw new IOException("Configuration changed while adding the group; retry the command");
            }
            writeMapping(file, root, contents);
            return true;
        }
    }

    private List<String> groupIds(byte[] bytes, String platform, String appId) throws IOException {
        String key = groupListKey(platform);
        LoaderOptions options = loaderOptions();
        try {
            Object root = new Yaml(new SafeConstructor(options)).load(new String(bytes, StandardCharsets.UTF_8));
            if (!(root instanceof Map<?, ?>)) throw new IOException("Configuration root must be a mapping");
            Object value = ((Map<?, ?>) root).get(platform);
            if (value != null && !(value instanceof Map<?, ?>)) throw new IOException("Bot section must be a mapping");
            Map<?, ?> section = value == null ? Collections.emptyMap() : (Map<?, ?>) value;
            if ("qq-official".equals(platform)
                    && (appId == null || !appId.equals(String.valueOf(section.get("app-id")).trim()))) {
                throw new IOException("Official bot AppID changed; reload before allowing a group");
            }
            Object entries = section.get(key);
            if (entries != null && !(entries instanceof List<?>)) throw new IOException("Group allowlist must be a sequence");
            LinkedHashSet<String> result = new LinkedHashSet<String>();
            if (entries != null) for (Object entry : (List<?>) entries) {
                if (!(entry instanceof String) && !(entry instanceof Number)) throw new IOException("Invalid group ID in configuration");
                result.add(canonicalGroupId(platform, String.valueOf(entry)));
            }
            return new ArrayList<String>(result);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid group allowlist configuration");
        }
    }

    private String canonicalGroupId(String platform, String value) throws IOException {
        if (value != null) value = value.trim();
        if ("onebot".equals(platform)) {
            try {
                long id = Long.parseLong(value);
                if (id > 0) return String.valueOf(id);
            } catch (NumberFormatException invalid) { /* Reject rather than truncate. */ }
        } else if ("qq-official".equals(platform) && haaa.shitbot.core.bot.BotIdentity.isOpenId(value)) {
            return value;
        }
        throw new IOException("Invalid group ID for the selected bot platform");
    }

    private String groupListKey(String platform) throws IOException {
        if ("onebot".equals(platform)) return "allowed-group-ids";
        if ("qq-official".equals(platform)) return "allowed-group-openids";
        throw new IOException("Unknown bot platform");
    }

    private Node field(MappingNode mapping, String key) {
        return find(mapping, new ScalarNode(Tag.STR, key, null, null, DumperOptions.ScalarStyle.PLAIN),
                Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>()));
    }

    private void putField(MappingNode mapping, String key, Node value) {
        for (int index = 0; index < mapping.getValue().size(); index++) {
            NodeTuple entry = mapping.getValue().get(index);
            if (entry.getKeyNode() instanceof ScalarNode && Tag.STR.equals(entry.getKeyNode().getTag())
                    && key.equals(((ScalarNode) entry.getKeyNode()).getValue())) {
                mapping.getValue().set(index, new NodeTuple(entry.getKeyNode(), value));
                return;
            }
        }
        mapping.getValue().add(new NodeTuple(new ScalarNode(Tag.STR, key, null, null, DumperOptions.ScalarStyle.PLAIN), value));
    }

    private void writeMapping(Path file, MappingNode mapping, byte[] previous) throws IOException {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setProcessComments(true);
        options.setIndent(2);
        options.setIndicatorIndent(2);
        options.setIndentWithIndicator(true);
        options.setSplitLines(false);
        if (new String(previous, StandardCharsets.UTF_8).contains("\r\n")) options.setLineBreak(DumperOptions.LineBreak.WIN);
        StringWriter writer = new StringWriter();
        new Yaml(options).serialize(mapping, writer);
        writeAtomically(file, writer.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Path resolve(String resource) throws IOException {
        Path file = directory.resolve(resource).normalize();
        if (!file.startsWith(directory) || file.equals(directory)) {
            throw new IOException("Configuration path escapes the data directory: " + resource);
        }
        return file;
    }

    private byte[] defaults(String resource) throws IOException {
        try (InputStream input = resources.apply(resource)) {
            if (input != null) {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                return output.toByteArray();
            }
        }
        String fallback;
        if (resource.startsWith("lang/") && !resource.equals(Translations.resourcePath(Translations.DEFAULT_LANGUAGE))) {
            fallback = Translations.resourcePath(Translations.DEFAULT_LANGUAGE);
        } else if (resource.startsWith("templates/") && !resource.equals(ImageTemplate.resourcePath(ImageTemplate.DEFAULT_TEMPLATE))) {
            fallback = ImageTemplate.resourcePath(ImageTemplate.DEFAULT_TEMPLATE);
        } else {
            throw new IOException("Embedded " + resource + " is missing");
        }
        return Files.readAllBytes(complete(fallback));
    }

    private MappingNode readMapping(byte[] bytes, String name) throws IOException {
        LoaderOptions options = loaderOptions();
        Yaml yaml = new Yaml(new SafeConstructor(options));
        String source = new String(bytes, StandardCharsets.UTF_8);
        try {
            // Construction validates duplicate keys and tags; composition retains comments.
            Object loaded = yaml.load(source);
            if (loaded != null && !(loaded instanceof Map<?, ?>)) {
                throw new IOException("YAML root must be a mapping: " + name);
            }
            options.setProcessComments(true);
            Node node = new Yaml(new SafeConstructor(options)).compose(new StringReader(source));
            if (node instanceof MappingNode && Tag.MAP.equals(node.getTag())) {
                return (MappingNode) node;
            }
            MappingNode empty = new MappingNode(Tag.MAP, new ArrayList<NodeTuple>(), DumperOptions.FlowStyle.BLOCK);
            if (node != null) {
                copyComments(node, empty);
            }
            return empty;
        } catch (RuntimeException exception) {
            throw new IOException("Invalid YAML configuration: " + name, exception);
        }
    }

    private LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(64);
        return options;
    }

    private boolean merge(MappingNode current, MappingNode defaults) {
        boolean changed = false;
        for (NodeTuple entry : defaults.getValue()) {
            Node key = entry.getKeyNode();
            if (!(key instanceof ScalarNode) || Tag.MERGE.equals(key.getTag())) {
                continue;
            }
            Node value = find(current, (ScalarNode) key,
                    Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>()));
            Node fallback = entry.getValueNode();
            if (value == null || (Tag.NULL.equals(value.getTag()) && !Tag.NULL.equals(fallback.getTag()))) {
                boolean replaced = false;
                for (int index = 0; index < current.getValue().size(); index++) {
                    NodeTuple existing = current.getValue().get(index);
                    if (sameKey(existing.getKeyNode(), (ScalarNode) key)) {
                        copyComments(existing.getValueNode(), fallback);
                        current.getValue().set(index, new NodeTuple(existing.getKeyNode(), fallback));
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    current.getValue().add(entry);
                }
                changed = true;
            } else if (value instanceof MappingNode && fallback instanceof MappingNode) {
                changed |= merge((MappingNode) value, (MappingNode) fallback);
            }
            // Lists and explicit scalar values belong to the administrator, including [] and "".
        }
        if (changed) {
            current.setFlowStyle(DumperOptions.FlowStyle.BLOCK);
        }
        return changed;
    }

    private Node find(Node node, ScalarNode key, Set<Node> visited) {
        if (!visited.add(node)) {
            return null;
        }
        if (node instanceof MappingNode) {
            MappingNode mapping = (MappingNode) node;
            for (NodeTuple entry : mapping.getValue()) {
                if (sameKey(entry.getKeyNode(), key)) {
                    return entry.getValueNode();
                }
            }
            for (NodeTuple entry : mapping.getValue()) {
                if (Tag.MERGE.equals(entry.getKeyNode().getTag())) {
                    Node inherited = find(entry.getValueNode(), key, visited);
                    if (inherited != null) {
                        return inherited;
                    }
                }
            }
        } else if (node instanceof SequenceNode) {
            for (Node element : ((SequenceNode) node).getValue()) {
                Node inherited = find(element, key, visited);
                if (inherited != null) {
                    return inherited;
                }
            }
        }
        return null;
    }

    private boolean sameKey(Node node, ScalarNode key) {
        return node instanceof ScalarNode && node.getTag().equals(key.getTag())
                && ((ScalarNode) node).getValue().equals(key.getValue());
    }

    private void copyComments(Node source, Node destination) {
        if (source.getBlockComments() != null && !source.getBlockComments().isEmpty()) {
            destination.setBlockComments(source.getBlockComments());
        }
        if (source.getInLineComments() != null && !source.getInLineComments().isEmpty()) {
            destination.setInLineComments(source.getInLineComments());
        }
        if (source.getEndComments() != null && !source.getEndComments().isEmpty()) {
            destination.setEndComments(source.getEndComments());
        }
    }

    private void writeAtomically(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "." + file.getFileName(), ".tmp");
        try {
            Files.write(temporary, bytes);
            backup(file);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
