package micronaut.example;

import fixture.loader.MigrationLoader;
import io.micronaut.context.ApplicationContext;
import io.micronaut.liquibase.LiquibaseResourceAccessor;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledInNativeImage;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExternalChangelogTest {

    @Test
    @EnabledInNativeImage
    void discoversIndividuallyRegisteredFilesWithoutLookingUpTheDirectory() throws Exception {
        // With --exact-reachability-metadata, the SQL files can be registered without
        // their directory. Fail on the same lookup even when the suite runs in default mode.
        var loader = new URLClassLoader(new URL[0], getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.equals("db/liquibase/") || name.equals("db/liquibase")) {
                    throw new AssertionError("The migration directory is not registered in the image");
                }
                return super.getResources(name);
            }
        };
        try (loader;
             var context = ApplicationContext.builder(loader).build();
             var accessor = new LiquibaseResourceAccessor(context.getEnvironment())) {
            var paths = accessor.search("db/liquibase/", true).stream()
                .map(resource -> resource.getPath()).sorted().toList();
            assertEquals(List.of("db/liquibase/01-create.sql", "db/liquibase/02-insert.sql"), paths);
        }
    }

    @Test
    void includesEmbeddedMigrationsWithAParentDelegatingClassLoader() throws Exception {
        // Inherit getResources so the image loader is the first place a directory lookup would go.
        var loader = new ClassLoader(getClass().getClassLoader()) { };
        assertMigrations(loader, "db/liquibase-changelog.xml", "included");
    }

    @Test
    void includeAllCombinesEmbeddedAndExternalMigrations(@TempDir Path root) throws Exception {
        Path directory = Files.createDirectories(root.resolve("db/liquibase"));
        writeMaster(root.resolve("db/external-master.xml"));
        // The first two migrations are bundled with the application. Only the class loader can find the third.
        Files.writeString(directory.resolve("03-external.sql"), """
            --liquibase formatted sql
            --changeset micronaut:include-all-external
            INSERT INTO native_image_include_all_test (marker) VALUES ('external');
            """);

        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            assertMigrations(loader, "db/external-master.xml", "external", "included");
            assertMigrations(new ClassLoader(loader) { }, "db/external-master.xml", "external", "included");
        }
    }

    @Test
    void includesMigrationsProvidedByACustomClassLoader(@TempDir Path root) throws Exception {
        writeExternalMigration(root.resolve("db/custom"));
        var loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.startsWith("db/custom/")) {
                    Path file = root.resolve(name);
                    if (Files.exists(file)) {
                        return Collections.enumeration(List.of(file.toUri().toURL()));
                    }
                }
                return super.getResources(name);
            }
        };
        assertMigrations(loader, "db/custom/master.xml", "external");
    }

    @Test
    void includesExternalMigrationsProvidedOnlyByFindResources(@TempDir Path root) throws Exception {
        writeExternalMigration(root.resolve("db/local"));
        var loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Enumeration<URL> findResources(String name) throws IOException {
                if (name.startsWith("db/local/") && Files.exists(root.resolve(name))) {
                    return Collections.enumeration(List.of(root.resolve(name).toUri().toURL()));
                }
                return Collections.emptyEnumeration();
            }
        };
        assertMigrations(loader, "db/local/master.xml", "external");
    }

    @Test
    void includesExternalMigrationsFromAClosedNamedModule(@TempDir Path root) throws Exception {
        // Only the lookup names are registered for exact mode. The files exist solely under the temporary root.
        writeExternalMigration(root.resolve("db/modular"));
        var loader = new MigrationLoader(getClass().getClassLoader(), root);
        Module module = loader.getClass().getModule();
        assertEquals("example.migrations", module.getName());
        assertFalse(module.isOpen(loader.getClass().getPackageName(), LiquibaseResourceAccessor.class.getModule()));
        assertMigrations(loader, "db/modular/master.xml", "external");
    }

    @Test
    void embeddedFileDoesNotHideAnExternalDirectory(@TempDir Path root) throws Exception {
        // The image contains a file at this path, while the external root contains a directory.
        writeExternalMigration(root.resolve("db/liquibase-changelog.xml"));
        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            assertMigrations(loader, "db/liquibase-changelog.xml/master.xml", "external");
        }
    }

    private static void writeExternalMigration(Path directory) throws IOException {
        Files.createDirectories(directory.resolve("liquibase"));
        writeMaster(directory.resolve("master.xml"));
        Files.writeString(directory.resolve("liquibase/01-external.sql"), """
            --liquibase formatted sql
            --changeset micronaut:external
            CREATE TABLE native_image_include_all_test AS SELECT 'external' AS marker;
            """);
    }

    private static void writeMaster(Path master) throws IOException {
        Files.writeString(master, """
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                    http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-3.1.xsd">
                <includeAll path="liquibase" relativeToChangelogFile="true"/>
            </databaseChangeLog>
            """);
    }

    private static void assertMigrations(ClassLoader loader, String master, String... markers) throws Exception {
        try (var context = ApplicationContext.builder(loader).build();
             var accessor = new LiquibaseResourceAccessor(context.getEnvironment());
             var connection = DriverManager.getConnection("jdbc:h2:mem:");
             var liquibase = new Liquibase(master, accessor, new JdbcConnection(connection))) {
            liquibase.update(new Contexts());

            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT marker FROM native_image_include_all_test ORDER BY marker")) {
                for (String marker : markers) {
                    assertTrue(rows.next());
                    assertEquals(marker, rows.getString("marker"));
                }
                assertFalse(rows.next());
            }
        }
    }
}
