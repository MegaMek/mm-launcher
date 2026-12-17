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

import com.sun.nio.file.ExtendedOpenOption;
import org.megamek.launcher.update.StrictPathSafety;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** One GUI per registry. Only the lock owner publishes a port and token, once, at startup. */
final class LauncherInstance implements AutoCloseable {
    private static final int TOKEN_BYTES = 16;
    private static final int ENDPOINT_BYTES = Integer.BYTES + TOKEN_BYTES;
    private static final int REQUEST_MILLIS = 2_000;
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    private final FileChannel channel;
    private final ServerSocket server;
    private final byte[] token = new byte[TOKEN_BYTES];

    private LauncherInstance(FileChannel channel) throws IOException {
        this.channel = channel;
        new SecureRandom().nextBytes(token);
        server = new ServerSocket(0, 10, LOOPBACK);
        try {
            ByteBuffer endpoint = ByteBuffer.allocate(ENDPOINT_BYTES);
            endpoint.putInt(server.getLocalPort()).put(token).flip();
            while (endpoint.hasRemaining()) channel.write(endpoint);
        } catch (IOException failure) {
            server.close();
            throw failure;
        }
    }

    /** Returns null only after the existing window handles the activation request. */
    static LauncherInstance claim(Path registry) throws IOException, InterruptedException, TimeoutException {
        // Shared with Flatpak, outside both the temporary folder and the registry migration target.
        Path home = StrictPathSafety.canonicalPlatformBase(Path.of(System.getProperty("user.home")));
        Path directory = Files.createDirectories(home.resolve(".mm-launcher"));
        StrictPathSafety.requireDirectory(directory, "launcher coordination folder");
        return claim(directory, registry, Duration.ofSeconds(10));
    }

    static LauncherInstance claim(Path directory, Path registry, Duration wait)
            throws IOException, InterruptedException, TimeoutException {
        UUID key = registryKey(registry, LauncherInstance::ignoresCase);
        Path file = directory.resolve("gui-" + key + ".lock");
        FileChannel channel = WINDOWS
                ? FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS, ExtendedOpenOption.NOSHARE_DELETE)
                : FileChannel.open(file, Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        LauncherInstance owner = null;
        try {
            long deadline = System.nanoTime() + wait.toNanos();
            while (!tryLock(channel)) {
                if (activate(channel, deadline)) return null;
                Thread.sleep(Math.min(100, remainingMillis(deadline)));
            }
            owner = new LauncherInstance(channel);
            return owner;
        } finally {
            if (owner == null) channel.close();
        }
    }

    private static boolean tryLock(FileChannel channel) throws IOException {
        try {
            // Windows prevents reads of locked bytes. Keep the port and token outside the lock.
            return channel.tryLock(ENDPOINT_BYTES, 1, false) != null;
        } catch (OverlappingFileLockException heldInThisJvm) {
            return false;
        }
    }

    private static int remainingMillis(long deadline) throws TimeoutException {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new TimeoutException("The launcher did not respond");
        return (int) Math.min(REQUEST_MILLIS, remaining);
    }

    private static boolean activate(FileChannel channel, long deadline) throws TimeoutException {
        try (Socket socket = new Socket()) {
            ByteBuffer endpoint = ByteBuffer.allocate(ENDPOINT_BYTES);
            if (channel.read(endpoint, 0) != ENDPOINT_BYTES) return false;
            int port = endpoint.flip().getInt();
            if (port < 1 || port > 65535) return false;
            socket.connect(new InetSocketAddress(LOOPBACK, port), remainingMillis(deadline));
            socket.setSoTimeout(remainingMillis(deadline));
            socket.getOutputStream().write(endpoint.array(), Integer.BYTES, TOKEN_BYTES);
            return socket.getInputStream().read() == 1;
        } catch (IOException unavailable) {
            // The owner may still be starting or shutting down. Retry the lock as well.
            return false;
        }
    }

    /** The action runs on Swing's event thread and returns false while the window isn't ready. */
    void listen(BooleanSupplier activateWindow) {
        Thread.ofVirtual().name("launcher-instance").start(() -> {
            while (!server.isClosed()) {
                try (Socket client = server.accept()) {
                    client.setSoTimeout(REQUEST_MILLIS);
                    if (!Arrays.equals(token, client.getInputStream().readNBytes(TOKEN_BYTES))) continue;
                    if (activateOnSwing(activateWindow)) client.getOutputStream().write(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException failure) {
                    System.err.println("WARNING: cannot raise launcher: " + failure.getCause());
                } catch (IOException disconnected) {
                    if (server.isClosed()) return;
                    System.err.println("WARNING: launcher activation failed: " + disconnected.getMessage());
                }
            }
        });
    }

    private boolean activateOnSwing(BooleanSupplier activateWindow)
            throws InterruptedException, ExecutionException {
        FutureTask<Boolean> activation = new FutureTask<>(() -> !server.isClosed() && activateWindow.getAsBoolean());
        SwingUtilities.invokeLater(activation);
        try {
            return activation.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException busy) {
            activation.cancel(false);
            return false;
        }
    }

    @Override
    public void close() {
        // Closing the channel releases the lock. Never delete or rewrite a successor's endpoint.
        try (channel) {
            server.close();
        } catch (IOException failure) {
            System.err.println("WARNING: cannot close launcher instance: " + failure.getMessage());
        }
    }

    @FunctionalInterface
    interface CaseProbe {
        boolean ignoresCase(Path directory) throws IOException;
    }

    static UUID registryKey(Path registry, CaseProbe probe) throws IOException {
        Path path = registry.toAbsolutePath().normalize();
        Path parent = path.getRoot();
        StringBuilder identity = new StringBuilder(parent.toString().toLowerCase(Locale.ROOT));
        // A mount point's name belongs to its parent. Its children can have different case rules.
        for (Path part : path) {
            Path entry = parent.resolve(part);
            if (Files.notExists(entry, LinkOption.NOFOLLOW_LINKS)) {
                String missing = parent.relativize(path).toString();
                identity.append(probe.ignoresCase(parent) ? missing.toLowerCase(Locale.ROOT) : missing);
                break;
            }
            String name = part.toString();
            String lower = name.toLowerCase(Locale.ROOT);
            identity.append(!name.equals(lower) && sameEntry(entry, lower) ? lower : name);
            if (!entry.equals(path)) identity.append(path.getFileSystem().getSeparator());
            parent = entry;
        }
        return UUID.nameUUIDFromBytes(identity.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static boolean sameEntry(Path entry, String spelling) throws IOException {
        Path alias = entry.resolveSibling(spelling);
        if (Files.isSymbolicLink(entry) || Files.isSymbolicLink(alias)
                || !Files.exists(alias, LinkOption.NOFOLLOW_LINKS)) return false;
        // Windows Path.equals (and thus isSameFile) ignores case even in case-sensitive directories.
        return WINDOWS ? entry.toRealPath().toString().equals(alias.toRealPath().toString())
                : Files.isSameFile(entry, alias);
    }

    private static boolean ignoresCase(Path directory) throws IOException {
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (Files.isSymbolicLink(entry)) continue;
                String name = entry.getFileName().toString();
                if (name.startsWith(".mm-case-")) continue;
                String other = name.toUpperCase(Locale.ROOT);
                if (other.equals(name)) other = name.toLowerCase(Locale.ROOT);
                if (other.equals(name)) continue;
                boolean insensitive = sameEntry(entry, other);
                if (Files.exists(entry, LinkOption.NOFOLLOW_LINKS)) return insensitive;
            }
        }
        // An empty folder offers no spelling to compare. Never create the registry or its parent.
        StrictPathSafety.requireDirectory(directory, "registry ancestor");
        Path probe = Files.createTempFile(directory, ".mm-case-", ".tmp");
        try {
            return sameEntry(probe, probe.getFileName().toString().toUpperCase(Locale.ROOT));
        } finally {
            Files.delete(probe);
        }
    }
}
