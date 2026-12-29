package micronaut.example;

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
        var loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.equals("db/liquibase/") || name.equals("db/liquibase")) {
                    throw new AssertionError("The migration directory is not registered in the image");
                }
                return super.getResources(name);
            }
        };
        try (var context = ApplicationContext.builder(loader).build();
             var accessor = new LiquibaseResourceAccessor(context.getEnvironment())) {
            var paths = accessor.search("db/liquibase/", true).stream()
                .map(resource -> resource.getPath()).sorted().toList();
            assertEquals(List.of("db/liquibase/01-create.sql", "db/liquibase/02-insert.sql"), paths);
        }
    }

    @Test
    void includeAllCombinesEmbeddedAndExternalMigrations(@TempDir Path root) throws Exception {
        Path directory = Files.createDirectories(root.resolve("db/liquibase"));
        Files.writeString(root.resolve("db/external-master.xml"), """
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                    http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-3.1.xsd">
                <includeAll path="liquibase" relativeToChangelogFile="true"/>
            </databaseChangeLog>
            """);
        // The first two migrations are bundled with the application. Only the class loader can find the third.
        Files.writeString(directory.resolve("03-external.sql"), """
            --liquibase formatted sql
            --changeset micronaut:include-all-external
            INSERT INTO native_image_include_all_test (marker) VALUES ('external');
            """);

        try (var loader = new URLClassLoader(new URL[]{root.toUri().toURL()}, getClass().getClassLoader());
             var context = ApplicationContext.builder(loader).build();
             var accessor = new LiquibaseResourceAccessor(context.getEnvironment());
             var connection = DriverManager.getConnection("jdbc:h2:mem:");
             var liquibase = new Liquibase("db/external-master.xml", accessor, new JdbcConnection(connection))) {
            liquibase.update(new Contexts());

            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT marker FROM native_image_include_all_test ORDER BY marker")) {
                assertTrue(rows.next());
                assertEquals("external", rows.getString(1));
                assertTrue(rows.next());
                assertEquals("included", rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }
}
