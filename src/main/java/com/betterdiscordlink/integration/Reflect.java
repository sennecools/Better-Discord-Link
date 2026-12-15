package com.betterdiscordlink.integration;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Guarded MethodHandle plumbing shared by the optional-mod hooks; no optional mod is ever linked at compile time. */
final class Reflect {
    static final Logger LOGGER = LoggerFactory.getLogger("BetterDiscordLink/Integrations");

    @FunctionalInterface
    interface Classes {
        Class<?> find(String name) throws ClassNotFoundException;

        static Classes of(ClassLoader loader) {
            return name -> Class.forName(name, false, loader);
        }
    }

    @FunctionalInterface
    interface Loader<T> {
        T load(Classes classes) throws ReflectiveOperationException;
    }

    private Reflect() {
    }

    static <T> T load(String label, Classes classes, Loader<T> loader) {
        try {
            T hook = loader.load(classes);
            LOGGER.info("{} integration enabled", label);
            return hook;
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            LOGGER.debug("{} is not installed", label);
            return null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.warn("{} is installed but its API is incompatible; integration disabled", label, e);
            return null;
        }
    }

    static MethodHandle method(Class<?> owner, String name, Class<?>... params) throws ReflectiveOperationException {
        return MethodHandles.publicLookup().unreflect(owner.getMethod(name, params));
    }

    static MethodHandle method(Class<?> owner, String name, int arity) throws ReflectiveOperationException {
        Method found = null;
        for (Method candidate : owner.getMethods()) {
            if (candidate.getName().equals(name) && candidate.getParameterCount() == arity
                    && !Modifier.isStatic(candidate.getModifiers()) && !candidate.isBridge()) {
                if (found != null) {
                    throw new NoSuchMethodException("Ambiguous " + owner.getName() + "." + name + "/" + arity);
                }
                found = candidate;
            }
        }
        if (found == null) {
            throw new NoSuchMethodException(owner.getName() + "." + name + "/" + arity);
        }
        return MethodHandles.publicLookup().unreflect(found);
    }

    static RuntimeException unchecked(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) {
            throw error;
        }
        if (failure instanceof RuntimeException runtime) {
            return runtime;
        }
        return new IllegalStateException(failure.getMessage(), failure);
    }

    static void warnOnce(AtomicBoolean logged, String message, Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) {
            throw error;
        }
        if (logged.compareAndSet(false, true)) {
            LOGGER.warn(message, failure);
        }
    }
}
