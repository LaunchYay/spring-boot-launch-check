package io.github.launchyay.launchcheck;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The settings of a project as Spring Boot sees them with one profile on: the profile's files over the common ones. */
final class Settings {
    private static final String[] ENDS = {".yaml", ".yml", ".properties"};
    private static final Pattern FROM_OUTSIDE = Pattern.compile("^\\$\\{[^:{}]+(?::([^{}]*))?\\}$");

    /** One value, and the file it stands in. */
    static final class Value {
        final String key;
        /** Null when only the environment gives it, so there is nothing to judge. */
        final String text;
        final String file;
        /** True when the environment can replace it: the text is the default of a ${NAME:default}. */
        final boolean changeable;

        Value(String key, String text, String file, boolean changeable) {
            this.key = key;
            this.text = text;
            this.file = file;
            this.changeable = changeable;
        }

        String where() {
            return key + " in " + file;
        }
    }

    final Map<String, Value> values = new LinkedHashMap<>();
    final List<String> files = new ArrayList<>();
    final List<String> unread = new ArrayList<>();
    String profile = "";

    /** With no profile wanted, prod, production or live is read when the project has one. */
    static Settings read(List<Path> resources, String wanted) throws IOException {
        Settings s = new Settings();
        s.profile = wanted != null && !wanted.trim().isEmpty() ? wanted.trim() : guess(resources);
        s.addAll(resources, "application");
        if (!s.profile.isEmpty()) {
            s.addAll(resources, "application-" + s.profile);
        }
        return s;
    }

    private void addAll(List<Path> resources, String name) throws IOException {
        for (Path root : resources) {
            for (Path dir : new Path[] {root, root.resolve("config")}) {
                for (String end : ENDS) {
                    Path f = dir.resolve(name + end);
                    if (Files.isRegularFile(f)) {
                        add(f, root.relativize(f).toString().replace('\\', '/'));
                    }
                }
            }
        }
    }

    private static String guess(List<Path> resources) throws IOException {
        for (String p : new String[] {"prod", "production", "live"}) {
            for (Path root : resources) {
                for (String end : ENDS) {
                    if (Files.isRegularFile(root.resolve("application-" + p + end)) || Files.isRegularFile(root.resolve("config/application-" + p + end))) {
                        return p;
                    }
                    Path common = root.resolve("application" + end);
                    if (Files.isRegularFile(common) && Pattern.compile("on-profile\\s*[:=]\\s*\"?" + p + "\\b").matcher(text(common)).find()) {
                        return p;
                    }
                }
            }
        }
        return "";
    }

    private static String text(Path f) throws IOException {
        return new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
    }

    private void add(Path file, String name) throws IOException {
        List<Map<String, String>> parts;
        try {
            parts = name.endsWith(".properties") ? properties(text(file)) : yaml(file);
        } catch (RuntimeException e) {
            unread.add(name); // for one, @name@ of Maven's filtering makes a YAML file unreadable as it stands
            return;
        }
        files.add(name);
        for (Map<String, String> part : parts) {
            String on = part.getOrDefault("spring.config.activate.on-profile", part.get("spring.profiles"));
            if (on == null || isOn(on)) {
                for (Map.Entry<String, String> e : part.entrySet()) {
                    put(e.getKey(), e.getValue(), name);
                }
            }
        }
    }

    private static List<Map<String, String>> properties(String text) throws IOException {
        List<Map<String, String>> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        for (String line : (text + "\n#---").split("\\R")) {
            if (!line.trim().matches("[#!]---")) {
                part.append(line).append('\n');
                continue;
            }
            Properties p = new Properties();
            p.load(new StringReader(part.toString()));
            Map<String, String> flat = new LinkedHashMap<>();
            for (String k : p.stringPropertyNames()) {
                flat.put(k, p.getProperty(k));
            }
            parts.add(flat);
            part.setLength(0);
        }
        return parts;
    }

    private static List<Map<String, String>> yaml(Path file) throws IOException {
        List<Map<String, String>> parts = new ArrayList<>();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (Object doc : new Yaml(new SafeConstructor(new LoaderOptions())).loadAll(r)) {
                Map<String, String> flat = new LinkedHashMap<>();
                flatten("", doc, flat);
                parts.add(flat);
            }
        }
        return parts;
    }

    private boolean isOn(String expression) {
        boolean any = false;
        for (String p : expression.split("[,|]")) {
            p = p.trim();
            any |= p.startsWith("!") ? !p.substring(1).trim().equals(profile) : p.equals(profile);
        }
        return any;
    }

    private static void flatten(String at, Object o, Map<String, String> out) {
        if (o instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                flatten(at.isEmpty() ? String.valueOf(e.getKey()) : at + "." + e.getKey(), e.getValue(), out);
            }
        } else if (o instanceof List) {
            List<?> l = (List<?>) o;
            if (l.stream().noneMatch(x -> x instanceof Map || x instanceof List)) {
                StringBuilder b = new StringBuilder();
                for (Object x : l) {
                    b.append(b.length() > 0 ? "," : "").append(x);
                }
                out.put(at, b.toString());
            } else {
                for (int i = 0; i < l.size(); i++) {
                    flatten(at + "[" + i + "]", l.get(i), out);
                }
            }
        } else if (o != null) {
            out.put(at, String.valueOf(o));
        }
    }

    private void put(String key, String text, String file) {
        String plain = text == null ? "" : text.trim();
        Matcher m = FROM_OUTSIDE.matcher(plain);
        boolean changeable = m.matches();
        values.put(bare(key), new Value(key, changeable ? m.group(1) : plain, file, changeable));
    }

    /** Spring's relaxed names: show-sql, showSql and SHOW_SQL are one. */
    private static String bare(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    /** The value, or null when it isn't set, or only by the environment. */
    Value get(String key) {
        Value v = values.get(bare(key));
        return v == null || v.text == null ? null : v;
    }

    /** Set in any way, also by the environment alone. */
    boolean has(String key) {
        return values.containsKey(bare(key));
    }

    /** The value when it is this text, else null. */
    Value when(String key, String pattern) {
        Value v = get(key);
        return v != null && v.text.matches("(?i)" + pattern) ? v : null;
    }
}
