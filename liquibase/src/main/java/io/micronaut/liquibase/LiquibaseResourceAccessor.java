/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.liquibase;

import io.micronaut.context.env.Environment;
import io.micronaut.core.util.NativeImageUtils;
import jakarta.inject.Singleton;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.FileSystemResourceAccessor;
import liquibase.resource.Resource;
import liquibase.resource.ResourceAccessor;
import liquibase.resource.ZipResourceAccessor;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Micronaut bean implementing {@link liquibase.resource.ResourceAccessor}.
 *
 * @author Sergio del Amo
 * @since 1.0.0
 */
@Singleton
public class LiquibaseResourceAccessor extends CompositeResourceAccessor {

    /**
     * @param environment The Micronaut environment
     */
    public LiquibaseResourceAccessor(Environment environment) {
        super(buildResourceAccessors(environment));
    }

    @Override
    public SortedSet<String> list(String relativeTo, String path, boolean includeFiles, boolean includeDirectories, boolean recursive) throws IOException {
        return super.list(normalize(relativeTo), path, includeFiles, includeDirectories, recursive);
    }

    @Override
    public List<Resource> getAll(String path) throws IOException {
        return super.getAll(normalize(path));
    }

    private String normalize(String path) {
        if (path != null) {
            if (path.startsWith("classpath:")) {
                path = path.substring(10);
            }
            if (path.startsWith("file:")) {
                path = path.substring(5);
            }
        }
        return path;
    }

    /**
     * @param environment The environment
     * @return A list of {@link ResourceAccessor} to look for migrations
     */
    protected static List<ResourceAccessor> buildResourceAccessors(Environment environment) {
        List<ResourceAccessor> accessors = new ArrayList<>(3);
        ClassLoader loader = environment.getClassLoader();
        if (NativeImageUtils.inImageRuntimeCode()) {
            try {
                accessors.add(new NativeImageResourceAccessor());
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot open the native image resource file system", e);
            }
            if (loader != ClassLoader.getSystemClassLoader()) {
                accessors.add(new MigrationClassLoaderAccessor(externalResources(loader)));
            }
        } else {
            accessors.add(new MigrationClassLoaderAccessor(loader));
        }
        accessors.add(new FileSystemResourceAccessor());
        return accessors;
    }

    private static ClassLoader externalResources(ClassLoader loader) {
        // Search parent first without sending unregistered paths to the image loader.
        var lookups = new ArrayList<NativeLookup>();
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            if (current instanceof URLClassLoader urls) {
                lookups.addFirst(urls::findResources);
            } else if (NativeLookup.CUSTOM.contains(current.getClass())) {
                // A custom getResources handles its own parents.
                lookups.addFirst(current::getResources);
                break;
            } else {
                MethodHandle find = NativeLookup.LOCAL.get(current.getClass());
                if (find != null) {
                    lookups.addFirst(NativeLookup.bind(find, current));
                }
            }
        }
        return new ClassLoader(loader) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                var locations = new ArrayList<URL>();
                for (NativeLookup lookup : lookups) {
                    locations.addAll(Collections.list(lookup.find(name)));
                }
                locations.removeIf(url -> "resource".equals(url.getProtocol()));
                return Collections.enumeration(locations);
            }
        };
    }

    @FunctionalInterface
    interface NativeLookup {
        // Populated by LiquibaseClassLoaderFeature at image build time.
        Set<Class<?>> CUSTOM = ConcurrentHashMap.newKeySet();
        Map<Class<?>, MethodHandle> LOCAL = new ConcurrentHashMap<>();

        Enumeration<URL> find(String name) throws IOException;

        @SuppressWarnings("unchecked")
        static NativeLookup bind(MethodHandle method, ClassLoader loader) {
            MethodHandle find = method.bindTo(loader);
            return name -> {
                try {
                    return (Enumeration<URL>) find.invokeExact(name);
                } catch (IOException | RuntimeException | Error e) {
                    throw e;
                } catch (Throwable e) {
                    throw new IOException("Cannot look up " + name, e);
                }
            };
        }
    }

    private static final class NativeImageResourceAccessor extends DirectoryResourceAccessor {
        private NativeImageResourceAccessor() throws IOException {
            super(nativeResourceFileSystem().getPath("/"));
        }

        @Override
        public List<Resource> getAll(String path) throws IOException {
            return contains(path) ? super.getAll(path) : List.of();
        }

        @Override
        public List<Resource> search(String path, SearchOptions options) throws IOException {
            return contains(path) ? super.search(path, options) : List.of();
        }

        // Even Files.exists can trigger a missing registration for an external migration.
        // Walk only entries listed by the image file system.
        private boolean contains(String path) throws IOException {
            Path directory = getRootPath();
            for (Path part : directory.resolve(path.replace('\\', '/')).normalize()) {
                if (!Files.isDirectory(directory)) {
                    return false;
                }
                // Compare names because listed image paths carry an entry ID.
                try (var entries = Files.list(directory)) {
                    if (entries.noneMatch(entry -> entry.getFileName().toString().equals(part.toString()))) {
                        return false;
                    }
                }
                directory = directory.resolve(part);
            }
            return true;
        }

        private static FileSystem nativeResourceFileSystem() throws IOException {
            // The file system is shared and the returned resources still need it after search completes.
            URI root = URI.create("resource:/");
            try {
                return FileSystems.newFileSystem(root, Map.of("create", "true"));
            } catch (FileSystemAlreadyExistsException e) {
                return FileSystems.getFileSystem(root);
            }
        }
    }

    private static final class MigrationClassLoaderAccessor extends ClassLoaderResourceAccessor {
        private final ClassLoader loader;

        private MigrationClassLoaderAccessor(ClassLoader loader) {
            super(loader);
            this.loader = loader;
        }

        @Override
        public List<Resource> search(String path, SearchOptions options) throws IOException {
            var locations = Collections.list(loader.getResources(path));
            addImplicitDirectories(locations, path);

            var results = new LinkedHashSet<Resource>();
            var ordinary = new ArrayList<URL>();
            for (URL location : locations) {
                String root = nestedRoot(location, path);
                if (root.isEmpty()) {
                    // Liquibase cannot strip a literal path such as "db/my changes/" from
                    // a URL ending in "db/my%20changes/". Pass the JAR root and path separately.
                    String url = location.toExternalForm();
                    ordinary.add(isLocalJar(url) ? URI.create(url.substring(0, url.indexOf("!/") + 2)).toURL() : location);
                } else {
                    // Flush preceding locations before this JAR so duplicate filenames keep classpath order.
                    if (!ordinary.isEmpty()) {
                        results.addAll(searchOrdinary(ordinary, path, options, null));
                        ordinary.clear();
                    }
                    results.addAll(searchJarDirectory(location, root, path, options));
                }
            }
            if (ordinary.size() == locations.size()) {
                return super.search(path, options);
            }
            // Only the last batch includes Liquibase's additional URLClassLoader accessors.
            results.addAll(searchOrdinary(ordinary, path, options, loader));
            return new ArrayList<>(results);
        }

        private static List<Resource> searchOrdinary(List<URL> locations, String path, SearchOptions options,
                                                      @Nullable ClassLoader parent) throws IOException {
            var view = new ClassLoader(parent) {
                @Override
                public Enumeration<URL> getResources(String name) throws IOException {
                    return name.equals(path) ? Collections.enumeration(locations) : super.getResources(name);
                }
            };
            try (var delegate = new ClassLoaderResourceAccessor(view)) {
                return delegate.search(path, options);
            } catch (Exception e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        /**
         * Both ordinary and nested JARs can omit directory entries. Insert their search
         * locations before the next visible root so Liquibase does not append them out of order.
         */
        private void addImplicitDirectories(List<URL> locations, String path) throws IOException {
            var roots = classpathRootsInReverseOrder();
            if (roots.stream().noneMatch(MigrationClassLoaderAccessor::isJarDirectory)) {
                return;
            }

            String encodedPath;
            try {
                encodedPath = new URI(null, null, "/" + path, null).getRawPath().substring(1);
            } catch (URISyntaxException e) {
                throw new IOException("Invalid search path " + path, e);
            }
            var directories = new ArrayList<String>();
            for (URL location : locations) {
                directories.add(withSlash(location.toExternalForm()));
            }
            int insertAt = locations.size();
            for (String root : roots) {
                String directory = withSlash(root + encodedPath);
                int index = directories.indexOf(directory);
                if (index >= 0) {
                    insertAt = index;
                } else if (isLocalJar(root)) {
                    // Skip absent optional archives without hiding errors from existing JARs.
                    if (Files.notExists(archivePath(root))) {
                        continue;
                    }
                    locations.add(insertAt, URI.create(directory).toURL());
                    directories.add(insertAt, directory);
                }
            }
        }

        private List<String> classpathRootsInReverseOrder() {
            var roots = new ArrayList<String>();
            // Walk child before parent and each URL list backwards to find the next visible root.
            for (ClassLoader current = loader; current != null; current = current.getParent()) {
                if (current instanceof URLClassLoader urlLoader) {
                    for (URL url : List.of(urlLoader.getURLs()).reversed()) {
                        roots.add(classpathRoot(url));
                    }
                }
            }
            return roots;
        }

        private static String classpathRoot(URL url) {
            String base = url.toExternalForm();
            if ("file".equals(url.getProtocol()) && !base.endsWith("/")) {
                String name = url.getPath().toLowerCase(Locale.ROOT);
                if (name.endsWith(".jar") || name.endsWith(".zip")) {
                    return "jar:" + base + "!/";
                }
            }
            return base;
        }

        private static String withSlash(String value) {
            return value.endsWith("/") ? value : value + "/";
        }

        private static boolean isJarDirectory(String url) {
            return isLocalJar(url) && !url.endsWith("!/");
        }

        private static boolean isLocalJar(String url) {
            int separator = url.indexOf("!/");
            return url.startsWith("jar:file:") && separator >= 0 && separator == url.lastIndexOf("!/");
        }

        private static Path archivePath(String url) {
            return Path.of(URI.create(url.substring("jar:".length(), url.indexOf("!/"))));
        }

        private static String nestedRoot(URL location, String path) {
            if (!isJarDirectory(location.toExternalForm())) {
                return "";
            }
            String archive = location.getPath();
            String entry = withSlash(URI.create(archive.substring(archive.indexOf("!/") + 1)).getPath().substring(1));
            String directory = withSlash(path);
            return entry.endsWith("/" + directory) ? entry.substring(0, entry.length() - directory.length()) : "";
        }

        private static List<Resource> searchJarDirectory(URL location, String root, String path, SearchOptions options) throws IOException {
            Path jar = archivePath(location.toExternalForm());
            try (var accessor = new ZipResourceAccessor(jar) {
                @Override
                protected Path getRootPath() {
                    return super.getRootPath().resolve(root);
                }
            }) {
                return accessor.search(path, options);
            } catch (Exception e) {
                throw new IOException("Cannot search " + location, e);
            }
        }
    }
}
