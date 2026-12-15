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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Keeps one graphical launcher open per user and registry. The first launcher holds an OS file
 * lock, which the OS releases if the process dies, and listens on loopback. A later launcher asks
 * it to come to the front and then quits.
 *
 * <p>The lock lives in the per-user runtime or temporary folder rather than beside the registry:
 * the registry's folder is created only when the user consents to a change, and the default
 * registry's migration requires that folder not to exist yet.</p>
 */
final class LauncherInstance implements AutoCloseable {
    /**
     * How long a later launcher keeps retrying while the running one neither answers nor lets go,
     * for example while it is closing or still starting up.
     */
    static final Duration WAIT = Duration.ofSeconds(10);
    private static final String ACTIVATE = "activate ";
    private static final String ACTIVATED = "activated";
    private static final int CONNECT_TIMEOUT_MILLIS = 1_000;
    private static final int READ_TIMEOUT_MILLIS = 2_000;
    private static final int MAX_MESSAGE = 256;
    private static final long RETRY_MILLIS = 200;
    /**
     * Temporary-folder cleaners remove files nobody has touched for days, and the XDG runtime
     * folder may drop files whose access time is older than six hours.
     */
    private static final int REFRESH_MILLIS = (int) Duration.ofHours(1).toMillis();
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    enum Outcome {
        /** This launcher holds the lock and should open its window. */
        PRIMARY,
        /** A running launcher came to the front; this one should quit. */
        ACTIVATED,
        /** A running launcher holds the lock but did not answer in time. */
        UNRESPONSIVE
    }

    /** {@code instance} is set only for {@link Outcome#PRIMARY}. */
    record Claim(Outcome outcome, LauncherInstance instance) {
    }

    private final FileChannel channel;
    private final FileLock lock;
    private final Path lockFile;
    private final Path endpoint;
    private final ServerSocket server;
    private final String token;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Runnable activation = () -> {
    };

    private LauncherInstance(FileChannel channel, FileLock lock, Path lockFile, Path endpoint,
                             ServerSocket server, String token) {
        this.channel = channel;
        this.lock = lock;
        this.lockFile = lockFile;
        this.endpoint = endpoint;
        this.server = server;
        this.token = token;
    }

    static Claim claim(Path registry) throws IOException, InterruptedException {
        return claim(runtimeDirectory(System.getProperty("os.name", ""), System::getenv,
                System.getProperty("java.io.tmpdir")), registry, WAIT);
    }

    static Claim claim(Path directory, Path registry, Duration wait)
            throws IOException, InterruptedException {
        String name = "megamek-launcher-" + key(registry);
        Path lockFile = directory.resolve(name + ".lock");
        Path endpoint = directory.resolve(name + ".endpoint");
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            LauncherInstance primary = tryPrimary(lockFile, endpoint);
            if (primary != null) return new Claim(Outcome.PRIMARY, primary);
            if (activate(endpoint)) return new Claim(Outcome.ACTIVATED, null);
            if (System.nanoTime() - deadline >= 0) return new Claim(Outcome.UNRESPONSIVE, null);
            Thread.sleep(RETRY_MILLIS);
        }
    }

    /**
     * Flatpak gives each sandbox its own runtime folder but shares {@code app/<id>} inside it
     * between every copy of the app. Linux uses the private, per-user runtime folder when it has
     * one. Windows and macOS temporary folders are already per user.
     */
    static Path runtimeDirectory(String osName, Function<String, String> environment,
                                 String temporary) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (!os.contains("win") && !os.contains("mac")) {
            Path runtime = existingAbsoluteDirectory(environment.apply("XDG_RUNTIME_DIR"));
            if (runtime != null) {
                String flatpak = environment.apply("FLATPAK_ID");
                if (flatpak != null && !flatpak.isBlank()) {
                    Path shared = existingAbsoluteDirectory(
                            runtime.resolve("app").resolve(flatpak).toString());
                    if (shared != null) return shared;
                }
                return runtime;
            }
        }
        return Path.of(temporary);
    }

    /** Runs on a background thread each time a later launcher asks this one to come forward. */
    void onActivate(Runnable action) {
        activation = action;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try {
            server.close();
        } catch (IOException ignored) {
            // The lock is still released below.
        }
        try {
            if (ownsEndpoint()) Files.delete(endpoint);
        } catch (IOException ignored) {
            // A later launcher replaces a stale endpoint.
        }
        try {
            lock.release();
        } catch (IOException ignored) {
            // Closing the channel releases it too.
        }
        try {
            channel.close();
        } catch (IOException ignored) {
            // The OS releases the lock when this process ends.
        }
    }

    private static LauncherInstance tryPrimary(Path lockFile, Path endpoint) throws IOException {
        // Windows would otherwise let a temporary-folder cleaner delete the held lock file, after
        // which the next launcher locks a new file and opens beside this one.
        FileChannel channel = WINDOWS
                ? open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        ExtendedOpenOption.NOSHARE_DELETE)
                : open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException held) {
            lock = null;
        } catch (IOException error) {
            channel.close();
            throw error;
        }
        if (lock == null) {
            channel.close();
            return null;
        }
        ServerSocket server = null;
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            server.setSoTimeout(REFRESH_MILLIS);
            byte[] random = new byte[16];
            new SecureRandom().nextBytes(random);
            LauncherInstance instance = new LauncherInstance(channel, lock, lockFile, endpoint,
                    server, HexFormat.of().formatHex(random));
            instance.writeEndpoint();
            Thread listener = new Thread(instance::serve, "launcher-instance");
            listener.setDaemon(true);
            listener.start();
            return instance;
        } catch (IOException | RuntimeException error) {
            if (server != null) server.close();
            channel.close();
            throw error;
        }
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket client = server.accept()) {
                client.setSoTimeout(READ_TIMEOUT_MILLIS);
                if (!(ACTIVATE + token).equals(readMessage(client.getInputStream()))) continue;
                OutputStream out = client.getOutputStream();
                out.write((ACTIVATED + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                activation.run();
            } catch (SocketTimeoutException idle) {
                refresh();
            } catch (IOException | RuntimeException error) {
                if (server.isClosed()) return;
            }
        }
    }

    /** Keeps both files looking fresh to cleaners, and restores the endpoint if one removed it. */
    private void refresh() {
        try {
            if (!ownsEndpoint()) writeEndpoint();
            FileTime now = FileTime.fromMillis(System.currentTimeMillis());
            for (Path file : new Path[] {lockFile, endpoint}) {
                Files.getFileAttributeView(file, BasicFileAttributeView.class,
                        LinkOption.NOFOLLOW_LINKS).setTimes(now, now, null);
            }
        } catch (IOException | RuntimeException ignored) {
            // Tried again at the next refresh.
        }
    }

    private void writeEndpoint() throws IOException {
        try (FileChannel out = open(endpoint, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            out.write(ByteBuffer.wrap(endpointText().getBytes(StandardCharsets.UTF_8)));
        }
    }

    private boolean ownsEndpoint() throws IOException {
        return Files.isRegularFile(endpoint, LinkOption.NOFOLLOW_LINKS)
                && Files.size(endpoint) <= MAX_MESSAGE
                && endpointText().equals(Files.readString(endpoint, StandardCharsets.UTF_8));
    }

    private String endpointText() {
        return server.getLocalPort() + " " + token;
    }

    private static boolean activate(Path endpoint) {
        int port;
        String token;
        try {
            if (!Files.isRegularFile(endpoint, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(endpoint) > MAX_MESSAGE) return false;
            String[] fields = Files.readString(endpoint, StandardCharsets.UTF_8).trim().split(" ");
            if (fields.length != 2) return false;
            port = Integer.parseInt(fields[0]);
            token = fields[1];
            if (port < 1 || port > 65_535) return false;
        } catch (IOException | NumberFormatException unreadable) {
            // The running launcher may still be writing it; the caller retries.
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port),
                    CONNECT_TIMEOUT_MILLIS);
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
            OutputStream out = socket.getOutputStream();
            out.write((ACTIVATE + token + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return ACTIVATED.equals(readMessage(socket.getInputStream()));
        } catch (IOException unreachable) {
            return false;
        }
    }

    private static String readMessage(InputStream in) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int next;
        while ((next = in.read()) != -1 && next != '\n') {
            if (message.size() >= MAX_MESSAGE) return null;
            message.write(next);
        }
        return message.toString(StandardCharsets.UTF_8);
    }

    private static FileChannel open(Path file, OpenOption... options) throws IOException {
        Set<OpenOption> set = new HashSet<>(Set.of(options));
        set.add(LinkOption.NOFOLLOW_LINKS);
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            FileAttribute<?> ownerOnly = PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------"));
            return FileChannel.open(file, set, ownerOnly);
        }
        return FileChannel.open(file, set);
    }

    /** Different users, and different registries of one user, each get their own launcher. */
    private static String key(Path registry) {
        String identity = System.getProperty("user.name", "") + '\n'
                + registry.toAbsolutePath().normalize();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static Path existingAbsoluteDirectory(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            Path path = Path.of(value);
            return path.isAbsolute() && Files.isDirectory(path) ? path : null;
        } catch (InvalidPathException invalid) {
            return null;
        }
    }
}
