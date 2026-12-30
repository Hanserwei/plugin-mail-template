package io.github.hanserwei.mailtemplate.contract;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Runs via verifyPluginJar. Always inspect the archive, never the test classpath. */
class PluginJarTest {
    private static final String MANIFEST = "console/ui-plugin.json";
    private static final String CLASSES = "io/github/hanserwei/mailtemplate/";

    @Test
    void verifiesReleaseContents() throws IOException {
        try (var jar = new ZipFile(System.getProperty("plugin.jar"))) {
            var plugin = YAMLMapper.builder().build().readTree(read(jar, "plugin.yaml"));
            assertEquals("plugin.halo.run/v1alpha1", plugin.required("apiVersion").asString());
            assertEquals("Plugin", plugin.required("kind").asString());
            assertEquals("plugin-mail-template", plugin.at("/metadata/name").asString());
            assertEquals(OverrideKey.OWNER, plugin.at("/metadata/name").asString());
            var spec = plugin.required("spec");
            assertEquals(System.getProperty("plugin.version"), spec.required("version").asString());
            assertEquals(">=2.28.0", spec.required("requires").asString());
            assertTrue(spec.required("enabled").isBoolean());
            assertFalse(spec.required("enabled").asBoolean());
            assertEquals("logo.svg", spec.required("logo").asString());

            var components = new String(read(jar, "META-INF/plugin-components.idx"), StandardCharsets.UTF_8)
                .lines().filter(line -> !line.startsWith("#")).toList();
            assertEquals(components.stream().distinct().sorted().toList(), components);
            assertTrue(components.contains("io.github.hanserwei.mailtemplate.MailTemplatePlugin"));
            for (var component : components) {
                read(jar, component.replace('.', '/') + ".class");
            }

            var manifest = JsonMapper.shared().readTree(read(jar, MANIFEST));
            assertEquals(Set.of("format", "entry", "style"), Set.copyOf(manifest.propertyNames()));
            assertEquals("esm", manifest.required("format").asString());
            for (var part : Set.of("entry", "style")) {
                var path = manifest.required(part).asString();
                var suffix = part.equals("entry") ? ".js" : ".css";
                assertTrue(path.matches("\\./([\\w-]+/)*[\\w-]+([.][\\w-]+)+") && path.endsWith(suffix), path);
                read(jar, "console/" + path.substring(2));
            }

            // Include lazy chunks and their styles. A stale resource or development file fails closed.
            var expected = new HashSet<>(Set.of("plugin.yaml", "logo.svg", "extensions/role-template.yaml",
                "META-INF/MANIFEST.MF", "META-INF/plugin-components.idx", CLASSES + "MailTemplatePlugin.class"));
            var dist = Path.of(System.getProperty("plugin.uiDist"));
            try (var files = Files.walk(dist)) {
                for (var file : files.filter(Files::isRegularFile).toList()) {
                    var name = "console/" + dist.relativize(file).toString().replace('\\', '/');
                    assertTrue(name.equals(MANIFEST)
                        || name.matches("console/(main|chunks/[\\w-]+)\\.[\\w-]+\\.js")
                        || name.matches("console/assets/[\\w-]+\\.[\\w-]+\\.css"), name);
                    expected.add(name);
                    assertArrayEquals(Files.readAllBytes(file), read(jar, name), name);
                }
            }
            var seen = new HashSet<String>();
            for (var entry : jar.stream().filter(e -> !e.isDirectory()).toList()) {
                var name = entry.getName();
                assertTrue(seen.add(name), "Duplicate entry: " + name);
                assertTrue(entry.getSize() > 0, "Empty entry: " + name);
                assertTrue(expected.remove(name)
                    || name.matches(CLASSES + "[\\w$/]+\\.class"), "Unexpected entry: " + name);
            }
            assertTrue(expected.isEmpty(), "Missing entries: " + expected);
        }
    }

    private static byte[] read(ZipFile jar, String name) throws IOException {
        var entry = jar.getEntry(name);
        assertNotNull(entry, name);
        assertFalse(entry.isDirectory(), name);
        try (var input = jar.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }
}
