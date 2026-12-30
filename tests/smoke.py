"""smoke.py BOOT_VERSION : asks start.spring.io for a new app, runs the plugin on it as it comes, with one mistake of each
kind, and mended; then starts the app with its mistakes and looks from outside. Every mistake has to be named, a mended
app has nothing left to mend, and nothing in the project may change. MVN = path of mvn, REPO = a local repository."""
import hashlib, io, json, os, re, shutil, subprocess, sys, tempfile, time, urllib.parse, urllib.request, zipfile
BOOT = sys.argv[1]; MVN = [os.environ.get('MVN', 'mvn'), '-B', '-ntp'] + (['-Dmaven.repo.local=' + os.environ['REPO']] if os.environ.get('REPO') else [])
PLUGIN = 'io.github.launchyay:launch-check-maven-plugin:1.0.0:check'; PORT = 8931
D = tempfile.mkdtemp(); bad = 0
q = urllib.parse.urlencode(dict(type='maven-project', language='java', bootVersion=BOOT if BOOT[0] != '3' else '4.0.11', baseDir='app', groupId='org.harbour', artifactId='app',
                                packageName='org.harbour.app', javaVersion='17', dependencies='web,thymeleaf,data-jpa,h2,actuator,mail'))
zipfile.ZipFile(io.BytesIO(urllib.request.urlopen('https://start.spring.io/starter.zip?' + q, timeout=60).read())).extractall(D)
A = D + '/app'
if BOOT[0] == '3':  # start.spring.io no longer gives this one, so its newest app is taken back to the older names
    p = open(A + '/pom.xml').read().replace('4.0.11', BOOT).replace('spring-boot-starter-webmvc</', 'spring-boot-starter-web</')
    p = re.sub(r'\s*<dependency>(?:(?!</dependency>).)*(?:h2console|-test)</artifactId>(?:(?!</dependency>).)*</dependency>', '', p, flags=re.S)
    open(A + '/pom.xml', 'w').write(p)
R = A + '/src/main/resources/'


def write(name, text):
    os.makedirs(os.path.dirname(R + name), exist_ok=True); open(R + name, 'w').write(text)


def clear():
    shutil.rmtree(R); os.makedirs(R)


def files():
    return {os.path.join(d, f): hashlib.md5(open(os.path.join(d, f), 'rb').read()).hexdigest() for d, _, fs in os.walk(A + '/src') for f in fs}


def check(*more):
    out = D + '/found.json'
    if os.path.exists(out): os.remove(out)
    before = files(); r = subprocess.run(MVN + [PLUGIN, '-Djson=' + out, *more], cwd=A, capture_output=True, text=True)
    if not os.path.exists(out): sys.exit(r.stdout[-3000:])
    say(before == files(), 'nothing in the project changed')
    return [(f['level'], f['check'], f['found'] + ' | ' + f['mend']) for f in json.load(open(out))], r


def say(ok, words):
    global bad
    bad += not ok; print('ok  ' if ok else 'FAIL', words, flush=True)


def want(found, level, name, words, there=True):
    say(any(l == level and c == name and words in t for l, c, t in found) == there, f"{'' if there else 'not: '}{level} {name}: {words}")


print('--- Spring Boot', BOOT, 'as it comes'); found, r = check()
want(found, 'mend', 'database', 'no address in the settings'); want(found, 'mend', 'mail', 'no server for it')
say(r.returncode != 0 and 'to mend before you launch' in r.stdout, 'the build stops')
say(check('-Dstop=false')[1].returncode == 0, 'with -Dstop=false it goes on')

print('--- one mistake of each kind'); clear()
write('application.yml', '''
spring:
  profiles: {active: dev}
  datasource: {url: "jdbc:h2:mem:shop", username: sa, password: password}
  h2: {console: {enabled: true}}
  jpa: {show-sql: true, hibernate: {ddl-auto: create-drop}}
  sql: {init: {mode: always}}
  mail: {host: localhost, password: "${MAIL_PASSWORD}"}
  thymeleaf: {cache: false}
management: {endpoints: {web: {exposure: {include: "*"}}}, endpoint: {env: {show-values: always}}}
server: {error: {include-stacktrace: always, include-message: always}, servlet: {session: {cookie: {secure: false}}}}
logging: {level: {root: DEBUG}}
app: {base-url: "http://localhost:8080", stripe: {api-key: sk_live_abc}, search: "http://localhost:9200", other-url: "${OTHER:http://localhost:1}", site-url: "x${SITE:http://localhost:2/}"}
''')
write('templates/index.html', '<html><head><title>Getting Started: Serving Web Content</title></head><body><p>Lorem ipsum</p><a href="http://localhost:8080/shop">a</a></body></html>')
write('static/robots.txt', 'User-agent: *\nDisallow: /\n'); found, r = check()
for name, words in (('profile', 'the one for your own work'), ('database', 'kept in memory'), ('h2 console', 'on:'), ('tables', 'thrown away'), ('mail', 'goes to a test server'), ('templates', 'read from disk'),
                    ('actuator', 'every endpoint'), ('actuator', 'shows the values'), ('errors', 'shows visitors your code'), ('session cookie', 'without https'), ('log', 'everything is written down'), ('address', 'Links in mails'),
                    ('passwords', 'spring.datasource.password in application.yml'), ('title', 'Getting Started'), ('filler text', 'Lorem ipsum'), ('address', 'works on your own computer only'), ('error page', 'Whitelabel'), ('robots.txt', 'stay away')):
    want(found, 'mend', name, words)
for name, words in (('log', 'every question'), ('tables', 'data.sql'), ('errors', 'the message of each exception'), ('passwords', 'app.stripe.api-key'), ('address', 'same machine'), ('address', 'http://localhost:1'), ('address', 'http://localhost:2/.'), ('icon', 'none')):
    want(found, 'look', name, words)
say('sk_live' not in r.stdout and not any('sk_live' in t for _, _, t in found), 'no password is ever printed')
want(found, 'look', 'passwords', 'mail.password', False)
want(check('-Dleave=database,icon')[0], 'mend', 'database', '', False)

print('--- the same app, started, from outside')
java = A + '/src/main/java/org/harbour/app/'
open(java + 'Home.java', 'w').write('package org.harbour.app; @org.springframework.stereotype.Controller class Home { @org.springframework.web.bind.annotation.GetMapping("/") String home() { return "index"; } }')
write('templates/index.html', '<html><head><meta name="robots" content="noindex"><meta property="og:image" content="/card.png"></head><body>Hello</body></html>')
b = subprocess.run(MVN + ['-q', 'package', '-Dmaven.test.skip=true'], cwd=A, capture_output=True, text=True)
jar = [A + '/target/' + f for f in os.listdir(A + '/target') if f.endswith('.jar')][0] if b.returncode == 0 else sys.exit(b.stdout[-2000:])
app = subprocess.Popen([os.path.join(os.environ['JAVA_HOME'], 'bin/java'), '-Xmx256m', '-jar', jar, f'--server.port={PORT}', '--logging.level.root=WARN'], stdout=open(D + '/log.txt', 'w'), stderr=subprocess.STDOUT)
try:
    for _ in range(120):
        try: urllib.request.urlopen(f'http://localhost:{PORT}/', timeout=2); break
        except OSError: time.sleep(1)
    else: sys.exit(open(D + '/log.txt').read()[-3000:])
    found, r = check(f'-Durl=http://localhost:{PORT}')
    for name, words in (('open to all', 'read /actuator/env'), ('open to all', 'read /actuator/configprops'), ('error page', 'a wrong link ends on'), ('search engines', 'noindex'), ('title', 'none'), ('description', 'none'), ('share picture', 'whole address'), ('robots.txt', 'stay away')):
        want(found, 'mend', name, words)
    print('     open:', [t for l, c, t in found if c == 'open to all'])
finally: app.kill()
want(check('-Durl=http://localhost:1')[0], 'mend', 'live page', "doesn't open")

print('--- mended'); clear()
write('application.properties', 'spring.profiles.active=${PROFILE:prod}\napp.base-url=http://localhost:8080\nspring.h2.console.enabled=true\nspring.datasource.password=${DB_PASSWORD}\nspring.mail.host=${MAIL_HOST}\n')
write('application-prod.properties', 'spring.datasource.url=jdbc:postgresql://db/shop\napp.base-url=https://harbour.org\nspring.h2.console.enabled=false\nspring.jpa.hibernate.ddl-auto=validate\nmanagement.endpoints.web.exposure.include=health,info\n')
write('templates/index.html', '<html><head><title>Harbour</title><link rel="icon" href="/i.svg"></head><body>Boats</body></html>'); write('templates/error/404.html', '<p>Not here</p>'); write('static/robots.txt', 'User-agent: BadBot\nDisallow: /\n\nUser-agent: *\nDisallow: /admin\n')
found, r = check('-Dall=true'); left = [f for f in found if f[0] != 'ok']
say(not left and r.returncode == 0 and 'with the profile prod' in r.stdout, f'nothing left to mend or look at {left}')
write('application.yml', 'spring:\n  application: {name: x}\n---\nspring:\n  config: {activate: {on-profile: prod}}\n  h2: {console: {enabled: true}}\n---\nspring:\n  config: {activate: {on-profile: dev}}\n  jpa: {hibernate: {ddl-auto: create}}\n')
os.remove(R + 'application-prod.properties'); os.remove(R + 'application.properties'); found, r = check()
want(found, 'mend', 'h2 console', 'on:'); want(found, 'mend', 'tables', '', False)
write('application.yml', 'spring:\n  application: {name: @project.name@}\n'); want(check()[0], 'look', 'settings', "couldn't be read")
shutil.rmtree(D); print('all right' if not bad else f'{bad} wrong'); sys.exit(bool(bad))
