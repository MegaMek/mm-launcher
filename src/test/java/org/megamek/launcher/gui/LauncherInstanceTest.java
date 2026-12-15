/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek Launcher.
 *
 * MegaMek Launcher is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek Launcher is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */

package org.megamek.launcher.gui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LauncherInstanceTest {
    private static final Duration WAIT = Duration.ofSeconds(5);

    @TempDir
    Path directory;

    @Test
    void secondLaunchWaitsForSwingToRaiseTheWindow() throws Exception {
        Path registry = directory.resolve("registry.json");
        try (LauncherInstance first = primary(registry)) {
            AtomicInteger attempts = new AtomicInteger();
            first.listen(() -> SwingUtilities.isEventDispatchThread() && attempts.incrementAndGet() > 1);
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
            assertEquals(2, attempts.get());
        }
    }

    @Test
    void aBlockedEventThreadDoesNotAcknowledgeActivation() throws Exception {
        Path registry = directory.resolve("registry.json");
        CountDownLatch resume = new CountDownLatch(1);
        try (LauncherInstance first = primary(registry)) {
            first.listen(() -> true);
            SwingUtilities.invokeLater(() -> {
                try {
                    resume.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertThrows(TimeoutException.class, () ->
                        LauncherInstance.claim(directory, registry, Duration.ofMillis(500)));
            } finally {
                resume.countDown();
            }
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
        }
    }

    @Test
    void registryCaseFollowsTheFilesystemEvenBeforeFirstSave() throws Exception {
        Files.createDirectory(directory.resolve("CaseProbe"));
        boolean insensitive = Files.exists(directory.resolve("caseprobe"));
        Path registry = directory.resolve("State").resolve("Registry.json");
        Path alias = directory.resolve("state").resolve("registry.json");
        try (LauncherInstance first = primary(registry)) {
            first.listen(() -> true);
            assertFalse(Files.exists(registry.getParent()));
            try (LauncherInstance other = LauncherInstance.claim(directory, alias, WAIT)) {
                assertEquals(insensitive, other == null);
            }
            Files.createDirectory(registry.getParent());
            Files.createFile(registry);
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
            try (LauncherInstance other = LauncherInstance.claim(directory, alias, WAIT)) {
                assertEquals(insensitive, other == null);
            }
        }
    }

    @Test
    void missingNamesFollowTheMountedVolumeRatherThanItsParent() throws Exception {
        Path mount = Files.createDirectory(directory.resolve("Volume"));
        Path registry = mount.resolve("State").resolve("Registry.json");
        Path variant = mount.resolve("state").resolve("registry.json");
        LauncherInstance.CaseProbe insensitiveMount = mount::equals;
        LauncherInstance.CaseProbe sensitiveMount = dir -> !mount.equals(dir);

        var beforeSave = LauncherInstance.registryKey(registry, insensitiveMount);
        assertEquals(beforeSave, LauncherInstance.registryKey(variant, insensitiveMount));
        assertNotEquals(LauncherInstance.registryKey(registry, sensitiveMount),
                LauncherInstance.registryKey(variant, sensitiveMount));
        assertFalse(Files.exists(registry.getParent()));
        Files.createDirectory(variant.getParent());
        Files.createFile(variant);
        assertEquals(beforeSave, LauncherInstance.registryKey(variant, insensitiveMount));
    }

    @Test
    void emptyRegistryFolderHasTheSameIdentityAfterFirstSave() throws Exception {
        Path folder = Files.createDirectory(directory.toRealPath().resolve("Empty"));
        Path registry = folder.resolve("Registry.json");
        try (LauncherInstance first = primary(registry)) {
            first.listen(() -> true);
            try (var files = Files.list(folder)) {
                assertTrue(files.findAny().isEmpty());
            }
            Files.createFile(registry);
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
        }
    }

    @Test
    void caseVariantSymlinkDoesNotMergeRegistriesOrChangeTheKeyOnFirstSave() throws Exception {
        Path parent = Files.createDirectory(directory.toRealPath().resolve("STATE"));
        Path link = parent.resolveSibling("state");
        assumeFalse(Files.exists(link), "requires a case-sensitive directory");
        try {
            Files.createSymbolicLink(link, parent);
        } catch (UnsupportedOperationException | IOException unavailable) {
            assumeTrue(false, "symbolic links are unavailable: " + unavailable.getMessage());
        }
        Path registry = parent.resolve("Nested").resolve("Registry.json");
        Path other = registry.resolveSibling("registry.json");
        try (LauncherInstance first = primary(registry);
             LauncherInstance second = primary(other)) {
            first.listen(() -> true);
            second.listen(() -> true);
            Files.createDirectory(registry.getParent());
            Files.createFile(registry);
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
            assertNull(LauncherInstance.claim(directory, other, WAIT));
        }
    }

    @Test
    void closingReleasesOnlyThisRegistry() throws Exception {
        Path registry = directory.resolve("registry.json");
        Path other = directory.resolve("sandbox.json");
        try (LauncherInstance sandbox = primary(other)) {
            sandbox.listen(() -> true);
            primary(registry).close();
            try (LauncherInstance next = primary(registry)) {
                assertNull(LauncherInstance.claim(directory, other, WAIT));
            }
        }
    }

    @Test
    void updateRelaunchCanClaimImmediatelyAfterTheOldJvmExits() throws Exception {
        Path registry = directory.resolve("registry.json");
        Process old = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), LauncherInstanceTest.class.getName(),
                directory.toString(), registry.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            FutureTask<String> ready = new FutureTask<>(old.inputReader()::readLine);
            Thread.ofVirtual().start(ready);
            assertEquals("ready", ready.get(15, TimeUnit.SECONDS));
            assertNull(LauncherInstance.claim(directory, registry, WAIT));
            old.getOutputStream().close();
            assertTrue(old.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, old.exitValue());
            try (LauncherInstance replacement = primary(registry)) {
                replacement.listen(() -> true);
                assertNull(LauncherInstance.claim(directory, registry, WAIT));
            }
        } finally {
            if (old.isAlive()) old.destroyForcibly().waitFor();
        }
    }

    /** Simulate the updater's System.exit without relying on a windowClosed event. */
    public static void main(String[] args) throws Exception {
        LauncherInstance instance = LauncherInstance.claim(Path.of(args[0]), Path.of(args[1]), WAIT);
        instance.listen(() -> true);
        System.out.println("ready");
        System.in.read();
        System.exit(0);
    }

    private LauncherInstance primary(Path forRegistry) throws Exception {
        LauncherInstance instance = LauncherInstance.claim(directory, forRegistry, WAIT);
        assertNotNull(instance);
        return instance;
    }
}
