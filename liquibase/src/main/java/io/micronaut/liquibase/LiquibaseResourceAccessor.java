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
import jakarta.inject.Singleton;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.FileSystemResourceAccessor;
import liquibase.resource.Resource;
import liquibase.resource.ResourceAccessor;
import liquibase.resource.ZipResourceAccessor;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;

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
        List<ResourceAccessor> resourceAccessors = new ArrayList<>(2);
        resourceAccessors.add(new MigrationClassLoaderAccessor(environment.getClassLoader()));
        resourceAccessors.add(new FileSystemResourceAccessor());
        return resourceAccessors;
    }

    private static final class MigrationClassLoaderAccessor extends ClassLoaderResourceAccessor {
        private final ClassLoader loader;

        private MigrationClassLoaderAccessor(ClassLoader loader) {
            super(loader);
            this.loader = loader;
        }

        @Override
        public List<Resource> search(String path, SearchOptions options) throws IOException {
            try {
                return super.search(path, options);
            } catch (IOException failure) {
                return searchNestedRoots(path, options, failure);
            }
        }

        private List<Resource> searchNestedRoots(String path, SearchOptions options, IOException failure) throws IOException {
            // Liquibase cannot open a classpath root such as app.jar!/MICRONAUT-INF/classes/.
            var locations = Collections.list(loader.getResources(path));
            var ordinary = new ArrayList<URL>();
            var results = new LinkedHashSet<Resource>();
            for (URL location : locations) {
                if (!searchJarDirectory(location, path, options, results)) {
                    ordinary.add(location);
                }
            }
            if (ordinary.size() == locations.size()) {
                throw failure;
            }

            // Keep the other roots and Liquibase's additional URLClassLoader accessors.
            var remaining = new ClassLoader(loader) {
                @Override
                public Enumeration<URL> getResources(String name) throws IOException {
                    return name.equals(path) ? Collections.enumeration(ordinary) : super.getResources(name);
                }
            };
            try (var delegate = new ClassLoaderResourceAccessor(remaining)) {
                results.addAll(delegate.search(path, options));
            } catch (Exception e) {
                throw new IOException(e.getMessage(), e);
            }
            return new ArrayList<>(results);
        }

        private static boolean searchJarDirectory(URL location, String path, SearchOptions options,
                                                  Set<Resource> results) throws IOException {
            if (!"jar".equals(location.getProtocol()) || !location.getPath().startsWith("file:")) {
                return false;
            }
            String archive = location.getPath();
            int separator = archive.indexOf("!/");
            if (separator < 0 || separator != archive.lastIndexOf("!/")) {
                return false;
            }
            String entry = URI.create(archive.substring(separator + 1)).getPath().substring(1);
            String directory = path.endsWith("/") ? path : path + "/";
            if (!entry.endsWith("/" + directory)) {
                return false;
            }
            String root = entry.substring(0, entry.length() - directory.length());
            // Let Liquibase apply depth and filename filters relative to the application root.
            try (var accessor = new ZipResourceAccessor(Path.of(URI.create(archive.substring(0, separator)))) {
                @Override
                protected Path getRootPath() {
                    return super.getRootPath().resolve(root);
                }
            }) {
                results.addAll(accessor.search(path, options));
                return true;
            } catch (Exception e) {
                throw new IOException("Cannot search " + location, e);
            }
        }
    }
}
