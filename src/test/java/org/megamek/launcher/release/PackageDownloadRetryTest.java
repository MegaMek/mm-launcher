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

package org.megamek.launcher.release;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.launcher.operation.OperationCancelledException;
import org.megamek.launcher.operation.OperationContext;
import org.megamek.launcher.operation.OperationType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackageDownloadRetryTest {
    private static final String RESET = "Received RST_STREAM: Protocol error";

    @TempDir Path temp;
    private final List<Duration> pauses = new ArrayList<>();

    @Test
    void interruptedTransferContinuesFromTheLastByteReceived() throws Exception {
        byte[] archive = packageArchive();
        int half = archive.length / 2;
        PackageServer server = new PackageServer(metadata(archive, true),
                offset -> part(archive, offset, half),
                offset -> part(archive, offset, archive.length));
        ByteArrayOutputStream log = new ByteArrayOutputStream();

        try (VerifiedPackageFetcher.Workspace workspace = fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".resume-",
                new PrintStream(log, true, StandardCharsets.UTF_8))) {
            assertArrayEquals(archive, Files.readAllBytes(workspace.staging().resolve("package.tar.gz")));
            assertTrue(Files.isRegularFile(workspace.extracted().resolve("MegaMek.jar")));
        }
        assertEquals(List.of(0L, (long) half), server.offsets);
        assertEquals(List.of(Duration.ofSeconds(2)), pauses);
        String output = log.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("RETRYING") && output.contains(RESET), output);
    }

    @Test
    void sourceThatIgnoresTheRangeStartsTheFileAgain() throws Exception {
        byte[] archive = packageArchive();
        int half = archive.length / 2;
        PackageServer server = new PackageServer(metadata(archive, true),
                offset -> part(archive, offset, half),
                offset -> part(archive, 0, archive.length));

        try (VerifiedPackageFetcher.Workspace workspace = fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".ignored-range-", quiet())) {
            assertArrayEquals(archive, Files.readAllBytes(workspace.staging().resolve("package.tar.gz")));
        }
        assertEquals(List.of(0L, (long) half), server.offsets);
    }

    @Test
    void withoutAPublishedDigestEveryRetryStartsFromTheFirstByte() throws Exception {
        byte[] archive = packageArchive();
        int half = archive.length / 2;
        PackageServer server = new PackageServer(metadata(archive, false),
                offset -> part(archive, offset, half),
                offset -> part(archive, offset, archive.length));

        try (VerifiedPackageFetcher.Workspace workspace = fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".digestless-", quiet())) {
            assertEquals(sha(archive), workspace.resolvedDigest().hex(),
                    "the computed digest covers one whole body");
        }
        assertEquals(List.of(0L, 0L), server.offsets);
    }

    @Test
    void retriesAreUsedUpOnlyByFailuresThatGetNoFurther() throws Exception {
        byte[] archive = packageArchive();
        int chunk = (archive.length + 7) / 8;
        List<PackageResponse> responses = new ArrayList<>();
        for (int attempt = 0; attempt < 8; attempt++) {
            responses.add(offset -> part(archive, offset,
                    (int) Math.min(offset + chunk, archive.length)));
        }
        PackageServer server = new PackageServer(metadata(archive, true),
                responses.toArray(PackageResponse[]::new));

        try (VerifiedPackageFetcher.Workspace workspace = fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".flaky-", quiet())) {
            assertArrayEquals(archive, Files.readAllBytes(workspace.staging().resolve("package.tar.gz")));
        }
        assertEquals((archive.length + chunk - 1) / chunk - 1, pauses.size());
        assertTrue(pauses.size() > VerifiedPackageFetcher.RETRY_DELAYS.size());
        assertTrue(pauses.stream().allMatch(Duration.ofSeconds(2)::equals),
                "each interruption after progress waits the shortest time again: " + pauses);
    }

    @Test
    void resetAfterTheLastByteIsVerifiedInsteadOfRetried() throws Exception {
        byte[] archive = packageArchive();
        PackageServer server = new PackageServer(metadata(archive, true),
                offset -> part(archive, offset, archive.length, true));

        try (VerifiedPackageFetcher.Workspace workspace = fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".reset-at-end-", quiet())) {
            assertArrayEquals(archive, Files.readAllBytes(workspace.staging().resolve("package.tar.gz")));
        }
        assertEquals(List.of(0L), server.offsets, "no unsatisfiable range is requested");
        assertEquals(List.of(), pauses);
    }

    @Test
    void restartsThatFailAtTheSamePlaceRunOutOfRetries() throws Exception {
        byte[] archive = packageArchive();
        int half = archive.length / 2;
        int attempts = VerifiedPackageFetcher.RETRY_DELAYS.size() + 1;
        List<PackageResponse> digestless = new ArrayList<>();
        List<PackageResponse> rangeIgnored = new ArrayList<>();
        for (int attempt = 0; attempt < attempts; attempt++) {
            digestless.add(offset -> part(archive, offset, half));
            rangeIgnored.add(offset -> part(archive, 0, half));
        }

        PackageServer whole = new PackageServer(metadata(archive, false),
                digestless.toArray(PackageResponse[]::new));
        IOException error = assertThrows(IOException.class, () -> fetcher(whole).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".same-prefix-", quiet()));
        assertEquals(RESET, error.getMessage());
        assertEquals(VerifiedPackageFetcher.RETRY_DELAYS, pauses);
        assertEquals(attempts, whole.offsets.size());

        pauses.clear();
        PackageServer ignoring = new PackageServer(metadata(archive, true),
                rangeIgnored.toArray(PackageResponse[]::new));
        assertThrows(IOException.class, () -> fetcher(ignoring).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".range-ignored-", quiet()));
        assertEquals(VerifiedPackageFetcher.RETRY_DELAYS, pauses);
    }

    @Test
    void sourceThatStaysDownFailsWithTheOriginalErrorAndRemovesTheWorkspace() throws Exception {
        byte[] archive = packageArchive();
        List<PackageResponse> responses = new ArrayList<>();
        for (int attempt = 0; attempt <= VerifiedPackageFetcher.RETRY_DELAYS.size(); attempt++) {
            responses.add(offset -> {
                throw new IOException(RESET);
            });
        }
        PackageServer server = new PackageServer(metadata(archive, true),
                responses.toArray(PackageResponse[]::new));

        IOException error = assertThrows(IOException.class, () -> fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".down-", quiet()));

        assertEquals(RESET, error.getMessage());
        assertEquals(VerifiedPackageFetcher.RETRY_DELAYS.size(), error.getSuppressed().length);
        assertEquals(VerifiedPackageFetcher.RETRY_DELAYS, pauses);
        assertEquals(VerifiedPackageFetcher.RETRY_DELAYS.size() + 1, server.offsets.size());
        try (var entries = Files.list(temp)) {
            assertTrue(entries.noneMatch(path -> path.getFileName().toString().startsWith(".down-")));
        }
    }

    @Test
    void serverErrorsAreRetriedButAMissingAssetIsNot() throws Exception {
        byte[] archive = packageArchive();
        PackageServer recovering = new PackageServer(metadata(archive, true),
                offset -> status(503),
                offset -> part(archive, offset, archive.length));
        fetcher(recovering).fetch(OfficialRepository.MEGAMEK, "v2", temp, ".unavailable-",
                quiet()).close();
        assertEquals(List.of(Duration.ofSeconds(2)), pauses);

        pauses.clear();
        PackageServer missing = new PackageServer(metadata(archive, true), offset -> status(404));
        IOException error = assertThrows(IOException.class, () -> fetcher(missing).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".missing-", quiet()));
        assertTrue(error.getMessage().contains("HTTP 404"), error.getMessage());
        assertEquals(List.of(), pauses);
    }

    @Test
    void continuationFromTheWrongByteIsRejected() throws Exception {
        byte[] archive = packageArchive();
        int half = archive.length / 2;
        PackageServer server = new PackageServer(metadata(archive, true),
                offset -> part(archive, offset, half),
                offset -> new ReleaseTransport.Response(206, headers(
                        "content-range", "bytes 1-" + (archive.length - 1) + "/" + archive.length),
                        new ByteArrayInputStream(Arrays.copyOfRange(archive, 1, archive.length))));

        IOException error = assertThrows(IOException.class, () -> fetcher(server).fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".wrong-range-", quiet()));

        assertTrue(error.getMessage().contains("Content-Range"), error.getMessage());
        assertEquals(List.of(Duration.ofSeconds(2)), pauses);
    }

    @Test
    void cancellingWhileWaitingToRetrySendsNoFurtherRequest() throws Exception {
        byte[] archive = packageArchive();
        PackageServer server = new PackageServer(metadata(archive, true),
                offset -> part(archive, offset, archive.length / 2),
                offset -> part(archive, offset, archive.length));
        OperationContext context = new OperationContext(OperationType.UPDATE_PREVIEW);
        VerifiedPackageFetcher fetcher = new VerifiedPackageFetcher(server, new SafeTarExtractor(),
                folder -> Long.MAX_VALUE, delay -> context.requestCancellation());

        assertThrows(OperationCancelledException.class, () -> fetcher.fetch(
                OfficialRepository.MEGAMEK, "v2", temp, ".cancelled-", quiet(), null, context));

        assertEquals(1, server.offsets.size());
    }

    private VerifiedPackageFetcher fetcher(ReleaseTransport transport) {
        return new VerifiedPackageFetcher(transport, new SafeTarExtractor(),
                folder -> Long.MAX_VALUE, pauses::add);
    }

    /** Serves bytes {@code offset..stopAt} of the archive and then fails like a reset stream. */
    private static ReleaseTransport.Response part(byte[] archive, long offset, int stopAt) {
        return part(archive, offset, stopAt, stopAt < archive.length);
    }

    private static ReleaseTransport.Response part(byte[] archive, long offset, int stopAt,
                                                  boolean reset) {
        int from = (int) offset;
        Map<String, List<String>> headers = from == 0
                ? headers("content-length", Integer.toString(archive.length))
                : headers("content-length", Integer.toString(archive.length - from),
                        "content-range", "bytes " + from + "-" + (archive.length - 1) + "/"
                                + archive.length);
        return new ReleaseTransport.Response(from == 0 ? 200 : 206, headers,
                new ByteArrayInputStream(Arrays.copyOfRange(archive, from, stopAt)) {
                    @Override
                    public synchronized int read(byte[] buffer, int at, int length) {
                        int count = super.read(buffer, at, length);
                        if (count < 0 && reset) throw new ResetError();
                        return count;
                    }
                });
    }

    private static ReleaseTransport.Response status(int status) {
        return new ReleaseTransport.Response(status, Map.of(), new ByteArrayInputStream(new byte[0]));
    }

    private static Map<String, List<String>> headers(String... namesAndValues) {
        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (int index = 0; index < namesAndValues.length; index += 2) {
            headers.put(namesAndValues[index], List.of(namesAndValues[index + 1]));
        }
        return headers;
    }

    private static byte[] packageArchive() throws Exception {
        Map<String, byte[]> files = Map.of(
                "MegaMek.jar", jar(),
                "lib/runtime.txt", "runtime".getBytes(StandardCharsets.UTF_8),
                "data/default.txt", "data".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(output);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.putArchiveEntry(new TarArchiveEntry("MegaMek-v2/"));
            tar.closeArchiveEntry();
            for (Map.Entry<String, byte[]> item : new TreeMap<>(files).entrySet()) {
                TarArchiveEntry entry = new TarArchiveEntry("MegaMek-v2/" + item.getKey());
                entry.setSize(item.getValue().length);
                tar.putArchiveEntry(entry);
                tar.write(item.getValue());
                tar.closeArchiveEntry();
            }
        }
        return output.toByteArray();
    }

    private static byte[] jar() throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "megamek.MegaMek");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(output, manifest)) {
            jar.putNextEntry(new JarEntry("megamek/Version.properties"));
            jar.write("major=2\nminor=0\npatch=0\n".getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        return output.toByteArray();
    }

    private static String metadata(byte[] archive, boolean published) throws Exception {
        String digest = published ? ",\"digest\":\"sha256:" + sha(archive) + "\"" : "";
        return """
                {"tag_name":"v2","name":"v2","draft":false,"prerelease":false,
                "html_url":"https://github.com/MegaMek/megamek/releases/tag/v2",
                "assets":[{"name":"MegaMek-v2.tar.gz","size":%d%s,
                "browser_download_url":"https://github.com/MegaMek/megamek/releases/download/v2/MegaMek-v2.tar.gz"}]}
                """.formatted(archive.length, digest);
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static PrintStream quiet() {
        return new PrintStream(new ByteArrayOutputStream());
    }

    @FunctionalInterface
    private interface PackageResponse {
        ReleaseTransport.Response open(long offset) throws IOException;
    }

    /** ByteArrayInputStream.read cannot throw a checked exception, so the reset travels unchecked. */
    private static final class ResetError extends RuntimeException {
    }

    private static final class PackageServer implements ReleaseTransport {
        private final String metadata;
        private final ArrayDeque<PackageResponse> packages;
        private final List<Long> offsets = new ArrayList<>();

        private PackageServer(String metadata, PackageResponse... packages) {
            this.metadata = metadata;
            this.packages = new ArrayDeque<>(List.of(packages));
        }

        @Override
        public Response get(URI uri, String accept) throws IOException {
            if (!"application/octet-stream".equals(accept)) {
                return new Response(200, Map.of(), new ByteArrayInputStream(
                        metadata.getBytes(StandardCharsets.UTF_8)));
            }
            return getFrom(uri, accept, 0);
        }

        @Override
        public Response getFrom(URI uri, String accept, long offset) throws IOException {
            offsets.add(offset);
            PackageResponse next = packages.poll();
            if (next == null) throw new IOException("unexpected package request");
            Response response = next.open(offset);
            return new Response(response.status(), response.headers(),
                    new java.io.FilterInputStream(response.body()) {
                        @Override
                        public int read(byte[] buffer, int at, int length) throws IOException {
                            try {
                                return super.read(buffer, at, length);
                            } catch (ResetError reset) {
                                throw new IOException(RESET);
                            }
                        }
                    });
        }
    }
}
