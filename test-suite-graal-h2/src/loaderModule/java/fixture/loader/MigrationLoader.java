package fixture.loader;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/** A named-module loader whose package is exported but not open for reflection. */
public final class MigrationLoader extends ClassLoader {
    private final Path root;

    public MigrationLoader(ClassLoader parent, Path root) {
        super(parent);
        this.root = root;
    }

    @Override
    protected Enumeration<URL> findResources(String name) throws IOException {
        if (name.startsWith("db/modular/") && Files.exists(root.resolve(name))) {
            return Collections.enumeration(List.of(root.resolve(name).toUri().toURL()));
        }
        return Collections.emptyEnumeration();
    }
}
