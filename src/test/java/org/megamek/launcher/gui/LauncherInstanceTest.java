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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LauncherInstanceTest {
    private static final Duration WAIT = Duration.ofMillis(600);

    @TempDir
    Path directory;

    private final Path registry = Path.of("state", "launcher-registry.json").toAbsolutePath();

    @Test
    void aSecondLauncherRaisesTheFirstAndQuits() throws Exception {
        try (LauncherInstance first = primary(registry)) {
            CountDownLatch raised = new CountDownLatch(1);
            first.onActivate(raised::countDown);

            LauncherInstance.Claim second = LauncherInstance.claim(directory, registry, WAIT);

            assertEquals(LauncherInstance.Outcome.ACTIVATED, second.outcome());
            assertNull(second.instance());
            assertTrue(raised.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void closingTheFirstLauncherLetsTheNextOneOpen() throws Exception {
        primary(registry).close();

        try (LauncherInstance next = primary(registry)) {
            assertTrue(next != null);
        }
    }

    @Test
    void aHeldLockThatNeverAnswersIsReportedAfterTheWait() throws Exception {
        try (LauncherInstance first = primary(registry)) {
            // Simulate a launcher that still holds the lock but stopped answering.
            Files.delete(endpoint());

            LauncherInstance.Claim second = LauncherInstance.claim(directory, registry, WAIT);

            assertEquals(LauncherInstance.Outcome.UNRESPONSIVE, second.outcome());
        }
    }

    @Test
    void closingKeepsAnEndpointThatAnotherLauncherWrote() throws Exception {
        LauncherInstance first = primary(registry);
        Path endpoint = endpoint();
        Files.writeString(endpoint, "1234 another-launcher");

        first.close();

        assertEquals("1234 another-launcher", Files.readString(endpoint));
    }

    private Path endpoint() throws Exception {
        try (Stream<Path> files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".endpoint"))
                    .findFirst().orElseThrow();
        }
    }

    @Test
    void eachRegistryHasItsOwnLauncher() throws Exception {
        Path other = Path.of("sandbox", "launcher-registry.json").toAbsolutePath();
        try (LauncherInstance first = primary(registry);
             LauncherInstance second = primary(other)) {
            assertTrue(first != second);
        }
    }

    @Test
    void flatpakCopiesShareTheirAppRuntimeFolder() throws Exception {
        Path runtime = Files.createDirectories(directory.resolve("run"));
        Path shared = Files.createDirectories(runtime.resolve("app").resolve("org.megamek.launcher"));

        assertEquals(shared, LauncherInstance.runtimeDirectory("Linux", name -> switch (name) {
            case "XDG_RUNTIME_DIR" -> runtime.toString();
            case "FLATPAK_ID" -> "org.megamek.launcher";
            default -> null;
        }, directory.resolve("tmp").toString()));
        assertEquals(runtime, LauncherInstance.runtimeDirectory("Linux",
                name -> name.equals("XDG_RUNTIME_DIR") ? runtime.toString() : null,
                directory.resolve("tmp").toString()));
        assertEquals(directory.resolve("tmp"), LauncherInstance.runtimeDirectory("Windows 11",
                name -> name.equals("XDG_RUNTIME_DIR") ? runtime.toString() : null,
                directory.resolve("tmp").toString()));
    }

    private LauncherInstance primary(Path forRegistry) throws Exception {
        LauncherInstance.Claim claim = LauncherInstance.claim(directory, forRegistry, WAIT);
        assertEquals(LauncherInstance.Outcome.PRIMARY, claim.outcome());
        return claim.instance();
    }
}
