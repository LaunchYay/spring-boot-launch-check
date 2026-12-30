package io.github.launchyay.launchcheck;

import io.github.launchyay.launchcheck.Finding.Level;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** What the project itself says: settings, templates and dependencies. It asks nothing of any server. */
final class ProjectChecks {
    private static final Pattern LOCAL = Pattern.compile("https?://(localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|[a-z0-9.-]+\\.(?:local|test))(?=[:/\\s\"'?#]|$)[^\\s\"'<>)}]*", Pattern.CASE_INSENSITIVE);
    /** app.url, site.base-url, web.redirect-uri: an address that goes out to visitors. */
    private static final Pattern PUBLIC_KEY = Pattern.compile("(?i)(.*\\.)?(app|site|web|website|front-?end|public)\\.(url|uri|address|domain|host)|(.*\\.)?[^.]*(base|site|public|front-?end|domain|redirect|callback)[^.]*");
    private static final Pattern SECRET = Pattern.compile("(?i)(^|[.\\-_])(password|passwd|secret|secret-?key|client-?secret|api-?key|access-?key|private-?key|token)$");
    private static final Pattern LOREM = Pattern.compile("(?i)lorem ipsum|dolor sit amet");
    private static final String PAGE = "\\.(html|ftlh?|mustache|jte)$";

    private final List<Path> resources;
    private final Settings set;
    /** groupId:artifactId of everything on the runtime classpath. */
    private final Set<String> libraries;
    private final List<Finding> found = new ArrayList<>();

    ProjectChecks(List<Path> resources, Settings set, Set<String> libraries) {
        this.resources = resources;
        this.set = set;
        this.libraries = libraries;
    }

    List<Finding> run() throws IOException {
        profile();
        database();
        tables();
        consoles();
        actuator();
        errors();
        logging();
        templates();
        mail();
        addresses();
        secrets();
        if (lib("spring-web") && anyFile(PAGE)) {
            pages();
        }
        return found;
    }

    private void say(Level level, String check, String text, String mend) {
        found.add(new Finding(level, check, text, mend));
    }

    /** MEND, or LOOK when the environment can still put it right. Nothing when v is null. */
    private void wrong(Settings.Value v, String check, String text) {
        if (v != null) {
            say(v.changeable ? Level.LOOK : Level.MEND, check, text + (v.changeable ? ", unless the environment says otherwise" : ""), v.where());
        }
    }

    private void look(Settings.Value v, String check, String text) {
        if (v != null) {
            say(Level.LOOK, check, text, v.where());
        }
    }

    private boolean lib(String... artifacts) {
        for (String a : artifacts) {
            for (String l : libraries) {
                if (l.endsWith(":" + a)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void profile() {
        Settings.Value v = set.when("spring.profiles.active", "(.*,)?\\s*(dev|develop|development|local|test)\\s*(,.*)?");
        wrong(v, "profile", "the one for your own work is on by itself, so the live app gets it too unless its start says otherwise");
        if (v == null) {
            say(Level.OK, "profile", set.profile.isEmpty() ? "none for work is switched on" : "read with '" + set.profile + "'", "");
        }
    }

    private void database() {
        String key = set.has("spring.datasource.url") ? "spring.datasource.url" : "spring.datasource.hikari.jdbc-url";
        Settings.Value memory = set.when(key, "jdbc:(h2|hsqldb|derby):(mem|memory):.*");
        wrong(memory, "database", "kept in memory, so every restart empties it");
        if (memory == null) {
            look(set.when(key, "jdbc:h2:.*"), "database", "H2 in a file. Is that file on a disk that stays, and in your backup?");
        }
        boolean told = set.has(key) || set.has("spring.datasource.jndi-name");
        if (!told && lib("spring-jdbc") && lib("h2", "hsqldb", "derby")) {
            boolean other = lib("postgresql", "mysql-connector-j", "mariadb-java-client", "mssql-jdbc", "ojdbc11", "ojdbc17", "sqlite-jdbc");
            say(other ? Level.LOOK : Level.MEND, "database", "no address in the settings, so " + (other ? "without one from your server " : "")
                    + "Spring Boot starts one in memory and every restart empties it", "spring.datasource.url");
        } else if (memory == null && told) {
            say(Level.OK, "database", "not in memory", "");
        }
    }

    private void tables() {
        String key = set.has("spring.jpa.hibernate.ddl-auto") ? "spring.jpa.hibernate.ddl-auto" : "spring.jpa.properties.hibernate.hbm2ddl.auto";
        wrong(set.when(key, "create|create-drop"), "tables", "thrown away and made again when the app starts");
        look(set.when(key, "update"), "tables", "changed by the app itself, and it never tells you what it couldn't change");
        look(set.when("spring.sql.init.mode", "always"), "tables", "schema.sql and data.sql run at every start, on the live database too");
    }

    private void consoles() {
        wrong(set.when("spring.h2.console.enabled", "true"), "h2 console", "on: a page where anybody who guesses the sign-in can change your data");
        look(set.when("spring.graphql.graphiql.enabled", "true"), "api pages", "GraphiQL is on, so visitors can try your API by hand");
        if (lib("springdoc-openapi-starter-webmvc-ui", "springdoc-openapi-starter-webflux-ui", "springdoc-openapi-ui") && set.when("springdoc.swagger-ui.enabled", "false") == null) {
            say(Level.LOOK, "api pages", "Swagger UI is open to everybody at /swagger-ui.html", "springdoc.swagger-ui.enabled=false, unless you want that");
        }
        wrong(set.when("server.servlet.session.cookie.secure", "false"), "session cookie", "is sent without https too");
    }

    private void actuator() {
        if (!lib("spring-boot-actuator")) {
            return;
        }
        Settings.Value v = set.get("management.endpoints.web.exposure.include");
        Set<String> open = new TreeSet<>();
        for (String e : v == null ? new String[0] : v.text.split(",")) {
            e = e.trim().replace("\"", "").replace("'", "");
            if (e.matches("\\*|env|heapdump|threaddump|configprops|beans|mappings|loggers|logfile|httpexchanges|sessions")) {
                open.add(e);
            }
        }
        Settings.Value not = set.get("management.endpoints.web.exposure.exclude");
        for (String e : not == null ? new String[0] : not.text.split(",")) {
            open.remove(e.trim());
        }
        if (open.isEmpty()) {
            say(Level.OK, "actuator", "shows nothing private", "");
        } else {
            String what = open.contains("*") ? "every endpoint" : String.join(", ", open);
            if (lib("spring-security-web") || set.has("management.server.port")) {
                look(v, "actuator", what + " can be asked over the web. Try /actuator/env when you are signed out");
            } else {
                wrong(v, "actuator", what + " can be asked over the web by anybody, and with it what your app knows");
            }
        }
        wrong(set.when("management.endpoint.env.show-values", "always"), "actuator", "shows the values of your settings, passwords too");
    }

    private void errors() {
        for (String at : new String[] {"server.error.", "spring.web.error."}) { // the second is its name in newer versions
            wrong(set.when(at + "include-stacktrace", "always|on[-_]?param|on[-_]?trace[-_]?param"), "errors", "an error shows visitors your code");
            look(set.when(at + "include-message", "always"), "errors", "visitors read the message of each exception. Is there ever something private in it?");
        }
    }

    private void logging() {
        wrong(set.when("debug", "true"), "log", "debug is on, so the log grows fast and hides what matters");
        wrong(set.when("trace", "true"), "log", "trace is on, so the log grows fast and hides what matters");
        wrong(set.when("logging.level.root", "debug|trace"), "log", "everything is written down, and that can hold passwords and what visitors send");
        look(set.when("spring.jpa.show-sql", "true"), "log", "every question to the database is printed");
    }

    private void templates() {
        for (String k : new String[] {"spring.thymeleaf.cache", "spring.freemarker.cache", "spring.mustache.servlet.cache"}) {
            wrong(set.when(k, "false"), "templates", "read from disk again for each visitor, which is slow");
        }
    }

    private void mail() {
        if (!lib("spring-boot-starter-mail", "spring-boot-mail")) {
            return;
        }
        if (!set.has("spring.mail.host") && !set.has("spring.mail.jndi-name")) {
            say(Level.MEND, "mail", "no server for it, so no mail ever leaves", "spring.mail.host");
        }
        wrong(set.when("spring.mail.host", "localhost|127\\.0\\.0\\.1|.*(mailtrap|mailhog|mailpit).*|(.*\\.)?example\\.(com|org|net)"), "mail", "goes to a test server, so visitors never get it");
    }

    private void addresses() {
        boolean any = false;
        for (Settings.Value v : set.values.values()) {
            Matcher m = LOCAL.matcher(v.text == null ? "" : v.text);
            if (m.find()) {
                any = true;
                if (PUBLIC_KEY.matcher(v.key).matches()) {
                    wrong(v, "address", m.group() + ". Links in mails and sign-ins are made from it");
                } else {
                    look(v, "address", m.group() + ". Right only for something on the same machine" + (v.changeable ? ", or when the environment says otherwise" : ""));
                }
            }
        }
        if (!any) {
            say(Level.OK, "address", "no test address in the settings", "");
        }
    }

    /** Names where a password stands, never the password. */
    private void secrets() {
        List<String> easy = new ArrayList<>();
        List<String> written = new ArrayList<>();
        for (Settings.Value v : set.values.values()) {
            if (v.text == null || v.text.isEmpty() || v.text.contains("${") || v.text.matches("(?i)\\{cipher\\}.*|ENC\\(.*\\)") || !SECRET.matcher(v.key).find()) {
                continue;
            }
            (v.text.matches("(?i)password|passw0rd|admin|root|secret|changeme|change-me|test|1234\\d*|user|default|sa") ? easy : written).add(v.where());
        }
        if (!easy.isEmpty()) {
            say(Level.MEND, "passwords", "one that everybody tries first", String.join("; ", easy));
        }
        if (!written.isEmpty()) {
            say(Level.LOOK, "passwords", "written in the project, so everybody with the code or the jar can read " + (written.size() == 1 ? "it" : "them"), String.join("; ", written));
        }
    }

    // pages

    private List<Path> files(String dir, String pattern) throws IOException {
        List<Path> out = new ArrayList<>();
        Pattern p = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        for (Path root : resources) {
            if (Files.isDirectory(root.resolve(dir))) {
                try (Stream<Path> s = Files.walk(root.resolve(dir))) {
                    s.filter(Files::isRegularFile).filter(f -> p.matcher(name(f)).find()).sorted().forEach(out::add);
                }
            }
        }
        return out;
    }

    private boolean anyFile(String pattern) throws IOException {
        for (String dir : new String[] {"static", "public", "META-INF/resources", "templates"}) {
            if (!files(dir, pattern).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private String name(Path f) {
        for (Path root : resources) {
            if (f.startsWith(root)) {
                return root.relativize(f).toString().replace('\\', '/');
            }
        }
        return f.toString();
    }

    private void pages() throws IOException {
        if (anyFile("/(error|error/(404|4xx))\\.[a-z]+$")) {
            say(Level.OK, "error page", "your own", "");
        } else {
            say(Level.MEND, "error page", "none of your own, so a wrong link ends on Spring's 'Whitelabel Error Page'", "templates/error/404.html, or templates/error.html for all");
        }
        boolean icon = anyFile("favicon|apple-touch-icon");
        List<Path> pages = new ArrayList<>();
        for (String dir : new String[] {"templates", "static", "public"}) {
            pages.addAll(files(dir, PAGE));
            for (Path f : files(dir, "^(static|public)/robots\\.txt$")) {
                if (Outside.shutsOut(new String(Files.readAllBytes(f), StandardCharsets.UTF_8))) {
                    say(Level.MEND, "robots.txt", "tells every search engine to stay away", name(f));
                }
            }
        }
        for (Path f : pages) {
            if (Files.size(f) < 2_000_000 && !name(f).matches(".*/(webjars|node_modules|vendor|libs?)/.*")) {
                icon |= page(f);
            }
        }
        if (!icon) {
            say(Level.LOOK, "icon", "none, so the tab of your page is blank", "static/favicon.ico");
        }
    }

    /** Looks at one page or template, and says whether it names an icon. */
    private boolean page(Path f) throws IOException {
        Document doc = Jsoup.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
        Matcher lorem = LOREM.matcher(doc.text());
        if (lorem.find()) {
            say(Level.MEND, "filler text", "'" + lorem.group() + "' is still there", name(f));
        }
        Set<String> seen = new TreeSet<>();
        for (Element e : doc.select("a[href],link[href],script[src],img[src],form[action],iframe[src],meta[content]")) {
            for (String a : new String[] {"href", "src", "action", "content"}) {
                Matcher m = LOCAL.matcher(e.attr(a));
                if (m.lookingAt() && seen.add(m.group())) {
                    say(Level.MEND, "address", m.group() + ", which works on your own computer only", name(f));
                }
            }
        }
        Element title = doc.selectFirst("head > title");
        if (title != null && !title.hasAttr("th:text") && !title.hasAttr("th:replace")
                && title.text().trim().matches("(?i)insert title here|title|document|getting started:.*|spring boot( app(lication)?)?|demo|untitled.*")) {
            say(Level.MEND, "title", "'" + title.text().trim() + "', from a template", name(f));
        }
        return !doc.select("link[rel~=(?i)icon]").isEmpty();
    }
}
