package io.github.launchyay.launchcheck;

import io.github.launchyay.launchcheck.Finding.Level;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

/**
 * Names what is easy to forget before a Spring Boot app goes live. It reads the application files, the templates and the
 * dependencies, and with an address it also looks from outside. It changes nothing.
 */
@Mojo(name = "check", requiresDependencyResolution = ResolutionScope.RUNTIME, threadSafe = true)
public class CheckMojo extends AbstractMojo {
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /** The live address, to look at from outside as well. Without it nothing is asked of any server. */
    @Parameter(property = "url")
    private String url;

    /** The profile that is on when the app is live. Left out: prod, production or live, when the project has one. */
    @Parameter(property = "profile")
    private String profile;

    /** Names of checks to leave out, with commas between them: {@code passwords,icon}. */
    @Parameter(property = "leave")
    private String leave;

    /** Also name what is fine. */
    @Parameter(property = "all", defaultValue = "false")
    private boolean all;

    /** Write the findings to this file too, as JSON. */
    @Parameter(property = "json")
    private File json;

    /** Stop the build when there is something to mend. */
    @Parameter(property = "stop", defaultValue = "true")
    private boolean stop;

    /** Made by Maven itself. */
    public CheckMojo() {}

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if ("pom".equals(project.getPackaging())) {
            return;
        }
        List<Finding> found;
        try {
            found = look();
            Set<String> out = new TreeSet<>();
            for (String l : leave == null ? new String[0] : leave.split(",")) {
                out.add(l.trim());
            }
            found.removeIf(f -> out.contains(f.check));
            if (json != null) {
                String text = found.stream().map(Finding::json).collect(Collectors.joining(",\n", "[", "]\n"));
                Files.write(json.toPath(), text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Stopped", e);
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Launch check couldn't read this: " + e.getMessage(), e);
        }
        long mend = found.stream().filter(f -> f.level == Level.MEND).count();
        for (Level level : Level.values()) {
            found.stream().filter(f -> f.level == level && (level != Level.OK || all)).forEach(this::print);
        }
        String end = (mend == 0 ? "Nothing" : String.valueOf(mend)) + " to mend before you launch";
        if (mend > 0 && stop) {
            throw new MojoFailureException(end + ". With -Dstop=false the build goes on");
        }
        getLog().info(end);
    }

    private List<Finding> look() throws IOException, InterruptedException {
        List<Finding> found = new ArrayList<>();
        List<Path> resources = new ArrayList<>();
        for (Resource r : project.getResources()) {
            Path p = new File(r.getDirectory()).toPath();
            if (Files.isDirectory(p) && !resources.contains(p)) {
                resources.add(p);
            }
        }
        Set<String> libraries = new TreeSet<>();
        for (Artifact a : project.getArtifacts()) {
            libraries.add(a.getGroupId() + ":" + a.getArtifactId());
        }
        if (libraries.contains("org.springframework.boot:spring-boot")) {
            Settings set = Settings.read(resources, profile);
            getLog().info("Read " + (set.files.isEmpty() ? "no application file" : String.join(", ", set.files))
                    + (set.profile.isEmpty() ? "" : ", with the profile " + set.profile));
            for (String f : set.unread) {
                found.add(new Finding(Level.LOOK, "settings", f + " couldn't be read, so nothing is said about it", ""));
            }
            found.addAll(new ProjectChecks(resources, set, libraries).run());
        } else {
            getLog().info("No Spring Boot in " + project.getArtifactId() + ", so only the address is looked at");
        }
        if (url != null && !url.trim().isEmpty()) {
            found.addAll(new Outside(url.trim()).run());
        }
        return found;
    }

    private void print(Finding f) {
        String line = String.format("%-4s %s: %s", f.level, f.check, f.found);
        if (f.level == Level.MEND) {
            getLog().warn(line);
        } else {
            getLog().info(line);
        }
        if (!f.mend.isEmpty()) {
            getLog().info("       " + f.mend);
        }
    }
}
