package io.micronaut.liquibase

import io.micronaut.context.env.Environment
import liquibase.Contexts
import liquibase.Liquibase
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ResourceAccessor
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class LiquibaseResourceAccessorSpec extends Specification {

    @TempDir
    Path tempDir

    void 'includeAll applies both changesets from #directory in a JAR classpath root #root'() {
        given:
        def urls = [applicationJar(root, [:], true, directory)]
        if (withDependency) {
            urls.add(ordinaryRoot('jar', 'unrelated.txt'))
        }
        def loader = new URLClassLoader(urls as URL[], (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)
        def connection = DriverManager.getConnection('jdbc:h2:mem:')
        def liquibase = new Liquibase('master.xml', accessor, new JdbcConnection(connection))

        when:
        liquibase.update(new Contexts())

        then:
        def result = connection.createStatement().executeQuery('SELECT filename FROM databasechangelog ORDER BY orderexecuted')
        result.next() && result.getString(1) == directory + '01.sql'
        result.next() && result.getString(1) == directory + '02.sql'
        !result.next()

        cleanup:
        liquibase?.close()
        accessor?.close()
        loader?.close()

        where:
        root                      | directory        | withDependency
        ''                        | 'db/changelog/'  | false
        'MICRONAUT-INF/classes/'  | 'db/changelog/'  | false
        'MICRONAUT-INF/classes/'  | 'db/my changes/' | true
    }

    void 'search preserves spaces in #path when ordinary and nested JARs both contain changesets'() {
        given:
        def ordinary = ordinaryRoot('jar', 'db/my changes/03.sql')
        def nested = applicationJar('MICRONAUT-INF/classes/', [:], false, 'db/my changes/')
        def loader = new URLClassLoader([ordinary, nested] as URL[], (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)

        expect:
        accessor.search(path, true)*.path.sort() == [
            'db/my changes/01.sql', 'db/my changes/02.sql', 'db/my changes/03.sql'
        ]

        cleanup:
        accessor?.close()
        loader?.close()

        where:
        path << ['db/my changes', 'db/my changes/']
    }

    void 'search finds files without a JAR directory entry alongside ordinary files and honors filters'() {
        given:
        def classes = tempDir.resolve('classes')
        Files.createDirectories(classes.resolve('db/changelog'))
        Files.createFile(classes.resolve('db/changelog/03.sql'))
        def urls = [applicationJar('MICRONAUT-INF/classes/', ['db/changelog/notes.txt': '', 'db/changelog/extra/ignored.sql': ''], false),
                    classes.toUri().toURL()] as URL[]
        def loader = new URLClassLoader(urls, (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)
        def options = new ResourceAccessor.SearchOptions()
        options.setTrimmedEndsWithFilter('.sql')
        options.setMaxDepth(1)

        expect:
        accessor.search('db/changelog/', options)*.path.sort() == [
            'db/changelog/01.sql', 'db/changelog/02.sql', 'db/changelog/03.sql'
        ]

        cleanup:
        accessor?.close()
        loader?.close()
    }

    void 'direct search accepts #path for a directory inside a JAR'() {
        given:
        def loader = new URLClassLoader([applicationJar('MICRONAUT-INF/classes/')] as URL[], (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)

        expect:
        accessor.search(path, new ResourceAccessor.SearchOptions())*.path.sort() == [
            'db/changelog/01.sql', 'db/changelog/02.sql'
        ]

        cleanup:
        accessor?.close()
        loader?.close()

        where:
        path << ['db/changelog', 'db/changelog/']
    }

    void 'a missing optional nested JAR does not prevent discovery in an existing directory'() {
        given:
        def missing = URI.create("jar:${tempDir.resolve('missing.jar').toUri()}!/MICRONAUT-INF/classes/").toURL()
        def classes = tempDir.resolve('classes')
        Files.createDirectories(classes.resolve('db/changelog'))
        def changelog = Files.createFile(classes.resolve('db/changelog/01.sql'))
        def loader = new URLClassLoader([missing, classes.toUri().toURL()] as URL[], (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)

        expect:
        accessor.search('db/changelog/', true)*.uri == [changelog.toUri()]

        cleanup:
        accessor?.close()
        loader?.close()
    }

    void 'duplicate changelogs keep classloader order with #kind first=#ordinaryFirst and nested directoryEntry=#directoryEntry'() {
        given:
        def name = 'db/changelog/01.sql'
        def ordinary = ordinaryRoot(kind, name)
        def nested = applicationJar('MICRONAUT-INF/classes/', [:], directoryEntry)
        def urls = ordinaryFirst ? [ordinary, nested] : [nested, ordinary]
        def loader = new URLClassLoader(urls as URL[], (ClassLoader) null)
        def environment = Stub(Environment) { getClassLoader() >> loader }
        def accessor = new LiquibaseResourceAccessor(environment)
        def expected = Collections.list(loader.getResources(name)).collect { resourceLocation(it.toURI()) }

        when:
        def matches = accessor.search('db/changelog/', true).findAll { it.path == name }

        then:
        expected.size() == 2
        matches.collect { resourceLocation(it.uri) } == expected

        cleanup:
        accessor?.close()
        loader?.close()

        where:
        kind        | ordinaryFirst | directoryEntry
        'directory' | true          | true
        'directory' | false         | true
        'directory' | true          | false
        'directory' | false         | false
        'jar'       | true          | true
        'jar'       | false         | true
        'jar'       | true          | false
        'jar'       | false         | false
    }

    private static URI resourceLocation(URI uri) {
        // Compare the full archive and entry, treating file:/ and file:/// as the same local path.
        uri.scheme == 'jar' ? URI.create(uri.rawSchemeSpecificPart) : uri
    }

    private URL ordinaryRoot(String kind, String name) {
        if (kind == 'directory') {
            def classes = tempDir.resolve('classes')
            Files.createDirectories(classes.resolve(name).parent)
            Files.writeString(classes.resolve(name), 'ordinary')
            return classes.toUri().toURL()
        }
        def jar = tempDir.resolve('ordinary.jar')
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { out ->
            // Only the file is present. A directory lookup cannot see this classpath root.
            out.putNextEntry(new JarEntry(name))
            out.write('ordinary'.bytes)
            out.closeEntry()
        }
        jar.toUri().toURL()
    }

    private URL applicationJar(String root, Map<String, String> extraFiles = [:], boolean directoryEntry = true, String directory = 'db/changelog/') {
        def jar = tempDir.resolve('sample app.jar').toFile()
        new JarOutputStream(jar.newOutputStream()).withCloseable { out ->
            if (directoryEntry) {
                out.putNextEntry(new JarEntry(root + directory))
                out.closeEntry()
            }
            [
                'master.xml': """<databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog https://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-latest.xsd">
                    <includeAll path="${directory}"/>
                </databaseChangeLog>""",
                (directory + '01.sql'): '--liquibase formatted sql\n--changeset test:1\nCREATE TABLE books (id INT);',
                (directory + '02.sql'): '--liquibase formatted sql\n--changeset test:2\nINSERT INTO books VALUES (1);'
            ].plus(extraFiles).each { name, contents ->
                out.putNextEntry(new JarEntry(root + name))
                out.write(contents.getBytes('UTF-8'))
                out.closeEntry()
            }
        }
        URI.create("jar:${jar.toPath().toUri()}!/${root}").toURL()
    }
}
