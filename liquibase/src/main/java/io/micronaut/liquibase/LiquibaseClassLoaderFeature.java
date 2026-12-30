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

import io.micronaut.core.annotation.Internal;
import io.micronaut.liquibase.LiquibaseResourceAccessor.NativeLookup;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeClassInitialization;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URLClassLoader;
import java.util.Enumeration;

/**
 * Resolve external resource lookups at image build time, before reflection metadata is restricted.
 */
@Internal
public final class LiquibaseClassLoaderFeature implements Feature {
    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        RuntimeClassInitialization.initializeAtBuildTime(NativeLookup.class);
        access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> registerLoader(type), ClassLoader.class);
    }

    private static void registerLoader(Class<?> type) {
        if (type.getModule() == ClassLoader.class.getModule() || URLClassLoader.class.isAssignableFrom(type)) {
            return;
        }
        try {
            if (type.getMethod("getResources", String.class).getDeclaringClass() != ClassLoader.class) {
                NativeLookup.CUSTOM.add(type);
            } else if (overridesFindResources(type)) {
                var signature = MethodType.methodType(Enumeration.class, String.class);
                if (type.getModule().isOpen(type.getPackageName(), LiquibaseClassLoaderFeature.class.getModule())) {
                    var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                    NativeLookup.LOCAL.put(type, lookup.findVirtual(type, "findResources", signature));
                } else {
                    // A closed module permits only the public lookup. In exact mode the image
                    // must know the resource names before getResources calls findResources.
                    NativeLookup.LOCAL.put(type, MethodHandles.publicLookup().findVirtual(ClassLoader.class, "getResources", signature));
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot resolve resource lookup for " + type.getName(), e);
        }
    }

    private static boolean overridesFindResources(Class<?> type) {
        for (Class<?> current = type; current != ClassLoader.class; current = current.getSuperclass()) {
            try {
                current.getDeclaredMethod("findResources", String.class);
                return true;
            } catch (NoSuchMethodException ignored) {
                // An intermediate loader may supply the protected override.
            }
        }
        return false;
    }
}
