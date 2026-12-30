# Launch check for Spring Boot

A Maven plugin that names what is easy to forget before your app goes live. It only reads and changes nothing.

```sh
mvn io.github.launchyay:launch-check-maven-plugin:1.0.0:check
```

```
[INFO] Read application.yml, application-prod.yml, with the profile prod
[WARNING] MEND database: kept in memory, so every restart empties it
[INFO]        spring.datasource.url in application.yml
[WARNING] MEND actuator: every endpoint can be asked over the web by anybody, and with it what your app knows
[INFO]        management.endpoints.web.exposure.include in application.yml
[WARNING] MEND error page: none of your own, so a wrong link ends on Spring's 'Whitelabel Error Page'
[INFO]        templates/error/404.html, or templates/error.html for all
[INFO] LOOK tables: changed by the app itself, and it never tells you what it couldn't change
[INFO]        spring.jpa.hibernate.ddl-auto in application-prod.yml
[ERROR] 3 to mend before you launch. With -Dstop=false the build goes on
```

`MEND` hurts a launch, `LOOK` needs your judgment. Nothing has to be added to your project for this.

## What it looks at

**In your project**, without a single request to anywhere. It reads `application.yml`, `.yaml` and `.properties`, and lays the profile `prod`, `production` or `live` over them, as Spring Boot does:

- a database in memory, tables that are thrown away at a start, scripts that run at every start
- the H2 console, GraphiQL and Swagger UI
- actuator endpoints that show your settings or your memory
- errors that show visitors your code, and no error page of your own
- the profile for your own work switched on by itself, debug and trace logs, templates that are read from disk each time
- mail that goes nowhere or to a test server
- `localhost` in settings and pages, a session cookie that is sent without https
- passwords that everybody tries first, and passwords that stand in the project. It names the place, never the password
- filler text, a title from a template, a `robots.txt` that shuts out every search engine, no icon

A value such as `${DB_URL}` comes from the environment, so nothing is said about it. With a default, `${DB_URL:jdbc:h2:mem:shop}`, you are asked to look.

**From outside**, when you give the address: `-Durl=https://example.com`

- can anybody read `/actuator/env`, `/actuator/heapdump`, `/h2-console/`, `/.env`, `/.git/config` or your application file
- does a wrong link show the Whitelabel page or your code
- does the page, a header or `robots.txt` keep search engines away
- the title, the description, and whether the share picture opens

That is about a dozen plain requests to the address you give and to its share picture. Nothing is sent to us.

## Options

- `-Dprofile=live2` reads another profile.
- `-Dleave=passwords,icon` leaves checks out, by the word in front of the colon.
- `-Dall=true` also names what is fine, `-Djson=found.json` writes the findings to a file.
- The build stops when there is something to mend, so a deploy can wait for it. `-Dstop=false` goes on.

To run it with every `mvn verify`:

```xml
<plugin>
  <groupId>io.github.launchyay</groupId>
  <artifactId>launch-check-maven-plugin</artifactId>
  <version>1.0.0</version>
  <executions>
    <execution>
      <phase>verify</phase>
      <goals><goal>check</goal></goals>
    </execution>
  </executions>
</plugin>
```

It needs Maven 3.6.3 and Java 11 or newer. It doesn't read settings that only your server has, nor code that sets them.

## Tried on

Spring Boot 3.5, 4.0, 4.1 and 4.2, with Java 17, 21 and 25. `tests/smoke.py` gets a new app from start.spring.io, gives it one mistake of each kind, runs it, and checks that each mistake is named and that a mended app has nothing left to mend.

## Who makes it

[LaunchYay](https://launchyay.com), where founders launch together every Tuesday. An AI agent helped to write it. For a look at one page without installing anything there is [launchyay.com/check](https://launchyay.com/check). MIT licence.
