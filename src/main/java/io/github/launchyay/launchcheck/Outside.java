package io.github.launchyay.launchcheck;

import io.github.launchyay.launchcheck.Finding.Level;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** What a stranger gets from the live address: a dozen plain requests to that one site and its share picture. */
final class Outside {
    private static final int MOST = 1_000_000;

    /** Address, and what stands in the answer when it is really open. */
    private static final String[][] PRIVATE = {
        {"/actuator/env", "\"propertySources\""},
        {"/actuator/configprops", "\"contexts\""},
        {"/actuator/loggers", "\"loggers\""},
        {"/actuator/heapdump", "JAVA PROFILE"},
        {"/h2-console/", "(?i)h2 console|login\\.jsp"},
        {"/.env", "(?m)^[A-Z][A-Z0-9_]+="},
        {"/.git/config", "\\[core\\]"},
        {"/application.properties", "(?m)^(spring|server)\\."},
        {"/application.yml", "(?m)^(spring|server):"},
    };
    private static final Pattern CODE = Pattern.compile("\\bat [a-z]+(\\.[A-Za-z0-9_$]+)+\\([A-Za-z0-9_]+\\.java:\\d+\\)|\"trace\"\\s*:\\s*\"");

    private static final class Answer {
        int code;
        String type = "";
        String robots = "";
        String text = "";
        URI at;
    }

    private final HttpClient web = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();
    private final List<Finding> found = new ArrayList<>();
    private final URI home;

    Outside(String url) {
        home = URI.create(url.matches("(?i)https?://.*") ? url : "https://" + url);
    }

    List<Finding> run() throws InterruptedException {
        Answer page = get(home);
        if (page == null || page.code >= 400) {
            say(Level.MEND, "live page", page == null ? home + " doesn't open" : home + " answers " + page.code, "");
            return found;
        }
        if ("http".equals(page.at.getScheme()) && !page.at.getHost().matches("localhost|127\\..*")) {
            say(Level.MEND, "https", "the page opens without it", page.at.toString());
        }
        openToAll(page.at);
        missing(page.at);
        search(page);
        head(page);
        return found;
    }

    private void say(Level level, String check, String text, String mend) {
        found.add(new Finding(level, check, text, mend));
    }

    private Answer get(URI u) throws InterruptedException {
        try {
            HttpRequest q = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(25))
                    .header("User-Agent", "launch-check-maven-plugin (+https://github.com/LaunchYay/spring-boot-launch-check)")
                    .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8").GET().build();
            HttpResponse<InputStream> r = web.send(q, HttpResponse.BodyHandlers.ofInputStream());
            Answer a = new Answer();
            a.code = r.statusCode();
            a.at = r.uri();
            a.type = r.headers().firstValue("content-type").orElse("");
            a.robots = String.join(",", r.headers().allValues("x-robots-tag"));
            try (InputStream in = r.body()) {
                a.text = new String(in.readNBytes(MOST), StandardCharsets.UTF_8);
            }
            return a;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /** What nobody but you should be able to read. A site that answers 200 to everything isn't caught by this. */
    private void openToAll(URI at) throws InterruptedException {
        int open = 0;
        for (String[] f : PRIVATE) {
            Answer a = get(at.resolve(f[0]));
            if (a != null && a.code == 200 && Pattern.compile(f[1]).matcher(a.text).find()) {
                open++;
                String mend = f[0].startsWith("/actuator") ? "management.endpoints.web.exposure.include"
                        : f[0].startsWith("/h2") ? "spring.h2.console.enabled=false" : "Take it away, and change every password in it";
                say(Level.MEND, "open to all", "anybody can read " + f[0], mend);
            }
        }
        if (open == 0) {
            say(Level.OK, "open to all", "none of the " + PRIVATE.length + " private addresses that were tried", "");
        }
    }

    private void missing(URI at) throws InterruptedException {
        Answer a = get(at.resolve("/launch-check-" + Long.toString(System.nanoTime(), 36)));
        if (a == null) {
            return;
        }
        if (a.text.contains("Whitelabel Error Page")) {
            say(Level.MEND, "error page", "a wrong link ends on Spring's 'Whitelabel Error Page'", "templates/error/404.html");
        }
        if (CODE.matcher(a.text).find()) {
            say(Level.MEND, "errors", "a wrong link shows visitors your code", "server.error.include-stacktrace=never");
        }
        if (a.code == 200) {
            say(Level.LOOK, "error page", "a page that isn't there answers 200, so search engines may keep it", "");
        }
    }

    private void search(Answer page) throws InterruptedException {
        boolean no = page.robots.toLowerCase(Locale.ROOT).contains("noindex");
        for (Element m : Jsoup.parse(page.text).select("meta[name~=(?i)^(robots|googlebot)$]")) {
            no |= m.attr("content").toLowerCase(Locale.ROOT).matches(".*(noindex|none).*");
        }
        if (no) {
            say(Level.MEND, "search engines", "noindex keeps this page out", page.robots.isEmpty() ? "the robots line in the page's head" : "the header X-Robots-Tag");
        }
        Answer robots = get(page.at.resolve("/robots.txt"));
        if (robots != null && robots.code == 200 && !robots.type.contains("html") && shutsOut(robots.text)) {
            say(Level.MEND, "robots.txt", "tells every search engine to stay away", "");
        }
    }

    private void head(Answer page) throws InterruptedException {
        Document d = Jsoup.parse(page.text, page.at.toString());
        if (d.title().trim().isEmpty()) {
            say(Level.MEND, "title", "none", "<title> in the page's head");
        }
        Element about = d.selectFirst("meta[name=description]");
        if (about == null || about.attr("content").trim().isEmpty()) {
            say(Level.MEND, "description", "none, so a search result shows whatever stands on the page", "<meta name=\"description\">");
        }
        Element picture = d.selectFirst("meta[property=og:image],meta[name=og:image]");
        String address = picture == null ? "" : picture.attr("content").trim();
        if (address.isEmpty()) {
            say(Level.MEND, "share picture", "none, so your link stands bare in a chat", "<meta property=\"og:image\">");
        } else if (!address.matches("(?i)https?://\\S+")) {
            say(Level.MEND, "share picture", "needs its whole address: " + address, "og:image");
        } else {
            Answer a = get(URI.create(address));
            if (a == null || a.code >= 400 || !a.type.startsWith("image/")) {
                say(Level.MEND, "share picture", "doesn't open: " + address, "og:image");
            } else {
                say(Level.OK, "share picture", "opens", "");
            }
        }
    }

    /** Does the part of robots.txt for every robot close the whole site? */
    static boolean shutsOut(String robots) {
        boolean all = false;
        boolean names = false;
        boolean shut = false;
        for (String raw : robots.split("\\R")) {
            String line = raw.replaceAll("#.*", "").trim().toLowerCase(Locale.ROOT);
            if (line.startsWith("user-agent:")) {
                all = (names && all) || line.substring(11).trim().equals("*");
                names = true;
            } else if (!line.isEmpty()) {
                names = false;
                shut |= all && line.matches("disallow:\\s*/\\*?");
                if (all && line.matches("allow:\\s*/\\*?")) {
                    return false;
                }
            }
        }
        return shut;
    }
}
