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

import org.megamek.launcher.internationalization.LocalizedText;
import org.megamek.launcher.operation.OperationContext;
import org.megamek.launcher.operation.OperationPhase;
import org.megamek.launcher.operation.OperationType;
import org.megamek.launcher.operation.ProgressUnit;
import org.megamek.launcher.update.StrictPathSafety;

import org.megamek.launcher.diagnostics.SanitizedErrors;

import java.io.IOException;
import java.io.PrintStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared, verified package acquisition boundary. A workspace owns exactly one random staging
 * directory and removes only that directory when closed.
 */
public final class VerifiedPackageFetcher {
    private static final String BUNDLE = "org.megamek.launcher.services";
    private static final int MAX_REDIRECTS = 5;
    private static final String PACKAGE_ACCEPT = "application/octet-stream";
    // Waits before each new request after a transfer is interrupted. Only failures that get no
    // further into the package than before use them up, so a long download on a slow, flaky
    // connection can survive any number of separate interruptions while a source that stays down
    // fails in about two minutes.
    static final List<Duration> RETRY_DELAYS = List.of(Duration.ofSeconds(2),
            Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofSeconds(30),
            Duration.ofSeconds(60));
    // The download, one unpacked copy (larger than the compressed package) and some headroom.
    private static final long SPACE_PER_PACKAGE_BYTE = 3;
    private final ReleaseTransport transport;
    private final ReleaseCatalog catalog;
    private final SafeTarExtractor extractor;
    private final SpaceProbe space;
    private final RetryPause pause;

    /** Reports the bytes this process may still write in a folder. */
    @FunctionalInterface
    interface SpaceProbe {
        long usableSpace(Path folder) throws IOException;
    }

    /** Waits before asking again for an interrupted package transfer. */
    @FunctionalInterface
    interface RetryPause {
        void pause(Duration delay) throws InterruptedException;
    }

    public VerifiedPackageFetcher(ReleaseTransport transport) {
        this(transport, new SafeTarExtractor());
    }

    VerifiedPackageFetcher(ReleaseTransport transport, SafeTarExtractor extractor) {
        this(transport, extractor, folder -> Files.getFileStore(folder).getUsableSpace());
    }

    VerifiedPackageFetcher(ReleaseTransport transport, SafeTarExtractor extractor,
                           SpaceProbe space) {
        this(transport, extractor, space, Thread::sleep);
    }

    VerifiedPackageFetcher(ReleaseTransport transport, SafeTarExtractor extractor,
                           SpaceProbe space, RetryPause pause) {
        this.transport = transport;
        this.pause = Objects.requireNonNull(pause, "pause");
        // The exact-release reads here are the last check before a transfer or Apply, so they
        // must see a release that was withdrawn or replaced moments ago.
        this.catalog = new ReleaseCatalog(transport.fresh());
        this.extractor = extractor;
        this.space = space;
    }

    /** Reads bounded JSON metadata without creating a package workspace or extracting anything. */
    public byte[] readMetadataAsset(OfficialRepository repository, ReleaseCatalog.Release release,
                                    ReleaseCatalog.Asset asset, int maximum)
            throws IOException, InterruptedException {
        if (release.draft() || !release.assets().contains(asset)
                || !asset.name().endsWith(".json") || maximum <= 0 || maximum > 1024 * 1024
                || asset.size() <= 0 || asset.size() > maximum) {
            throw new IOException("metadata asset identity or size is invalid");
        }
        ReleaseCatalog.validateInitialAssetUri(repository, release.tag(), asset);
        try (ReleaseTransport.Response response = openWholeDownload(asset.url(),
                OperationContext.none(OperationType.UPDATE_PREVIEW))) {
            requireContentLength(response, asset);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = response.body().read(buffer)) >= 0) {
                if (count == 0) continue;
                if (output.size() > asset.size() - count) {
                    throw new IOException("metadata download exceeds declared size");
                }
                output.write(buffer, 0, count);
            }
            byte[] bytes = output.toByteArray();
            if (bytes.length != asset.size()) throw new IOException("metadata download is truncated");
            verifyDigest(asset, java.util.HexFormat.of().formatHex(sha256().digest(bytes)));
            return bytes;
        }
    }

    private ReleaseTransport.Response openWholeDownload(URI initial, OperationContext context)
            throws IOException, InterruptedException {
        try {
            return openDownload(initial, context, 0);
        } catch (TransferInterruptedException interrupted) {
            throw interrupted.original();
        }
    }

    /**
     * Follows the asset's redirects to a 200 response, or to a 206 one when {@code offset} asks to
     * continue from that byte. Failures a new request may get past are thrown as
     * {@link TransferInterruptedException}.
     */
    private ReleaseTransport.Response openDownload(URI initial, OperationContext context, long offset)
            throws IOException, InterruptedException {
        URI uri = initial;
        for (int redirects = 0; ; redirects++) {
            context.checkpoint();
            ReleaseCatalog.validateDownloadUri(uri, redirects == 0);
            ReleaseTransport.Response response;
            try {
                response = offset == 0 ? transport.get(uri, PACKAGE_ACCEPT)
                        : transport.getFrom(uri, PACKAGE_ACCEPT, offset);
            } catch (IOException error) {
                throw new TransferInterruptedException(error);
            }
            if (response.status() == 200 || (offset > 0 && response.status() == 206)) {
                return response;
            }
            try (response) {
                if (response.status() >= 500 && response.status() <= 599) {
                    throw new TransferInterruptedException(new IOException(
                            "release asset download returned HTTP " + response.status()));
                }
                if (response.status() < 300 || response.status() > 399) {
                    throw new IOException("release asset download returned HTTP " + response.status());
                }
                if (redirects >= MAX_REDIRECTS) throw new IOException("too many download redirects");
                String location = response.firstHeader("location");
                if (location == null) throw new IOException("download redirect has no Location");
                try {
                    uri = uri.resolve(URI.create(location));
                } catch (IllegalArgumentException error) {
                    throw new IOException("download redirect has invalid Location", error);
                }
                ReleaseCatalog.validateDownloadUri(uri, false);
            }
        }
    }

    private static void requireContentLength(ReleaseTransport.Response response,
                                              ReleaseCatalog.Asset asset) throws IOException {
        String length = response.firstHeader("content-length");
        if (length == null) return;
        try {
            if (Long.parseLong(length) != asset.size()) {
                throw new IOException("download Content-Length differs from release metadata");
            }
        } catch (NumberFormatException error) {
            throw new IOException("download Content-Length is invalid", error);
        }
    }

    /** A 206 response must carry exactly the rest of the package, from the requested byte on. */
    private static void requireContinuation(ReleaseTransport.Response response,
                                            ReleaseCatalog.Asset asset, long offset)
            throws IOException {
        String range = response.firstHeader("content-range");
        String expected = "bytes " + offset + "-" + (asset.size() - 1) + "/" + asset.size();
        if (range == null || !range.trim().equalsIgnoreCase(expected)) {
            throw new IOException("resumed download Content-Range does not continue the package");
        }
        String length = response.firstHeader("content-length");
        if (length == null) return;
        try {
            if (Long.parseLong(length) != asset.size() - offset) {
                throw new IOException("resumed download Content-Length does not match the rest "
                        + "of the package");
            }
        } catch (NumberFormatException error) {
            throw new IOException("download Content-Length is invalid", error);
        }
    }

    private static PackageDigest.Sha256 verifyDigest(ReleaseCatalog.Asset asset, String actual)
            throws IOException {
        if (asset.publishedDigest().orElse(null) instanceof PackageDigest.ValidPublished published) {
            if (!actual.equals(published.value().hex())) throw new IOException("download SHA-256 mismatch");
            return published.value();
        }
        if (asset.publishedDigest().orElse(null) instanceof PackageDigest.MalformedPublished) {
            throw new IOException("published SHA-256 is malformed");
        }
        return PackageDigest.computed(actual);
    }

    public Workspace fetch(OfficialRepository repository, String tag, Path safeParent,
                           String stagingPrefix, PrintStream progress)
            throws IOException, InterruptedException {
        return fetch(repository, tag, safeParent, stagingPrefix, progress, null,
                OperationContext.none(OperationType.UPDATE_PREVIEW));
    }

    public Workspace fetch(OfficialRepository repository, String tag, Path safeParent,
                           String stagingPrefix, PrintStream progress, ExpectedAsset expected)
            throws IOException, InterruptedException {
        return fetch(repository, tag, safeParent, stagingPrefix, progress, expected,
                OperationContext.none(OperationType.UPDATE_PREVIEW));
    }

    public Workspace fetch(OfficialRepository repository, String tag, Path safeParent,
                           String stagingPrefix, PrintStream progress, ExpectedAsset expected,
                           OperationContext context)
            throws IOException, InterruptedException {
        try (OperationContext.WorkerRegistration ignored = context.activate()) {
            context.phase(OperationPhase.METADATA, LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.resolvingMetadata"));
            ReleaseCatalog.Release release = catalog.exact(repository, tag);
            ReleaseCatalog.Asset selected = catalog.selectInstallAsset(repository, release);
            ReleaseCatalog.Asset asset = resolveExpectedAsset(release, selected, expected);
            release = ReleaseCatalog.withAsset(release, selected, asset);
            requireSpace(safeParent, asset.size());
            Path staging = createOwnedStaging(safeParent, stagingPrefix);
            try {
                Path archive = staging.resolve("package.tar.gz");
                PackageDigest.Sha256 resolvedDigest =
                        download(repository, release.tag(), asset, archive, progress, context);
                context.phase(OperationPhase.EXTRACT, LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.openingArchive"));
                Path extracted = extractor.extract(archive, staging.resolve("expanded"), context,
                        OperationPhase.EXTRACT);
                requireSuiteProductVersion(repository, release.tag(), extracted, expected);
                return new Workspace(staging, archive, extracted, release, asset,
                        resolvedDigest, FileIdentity.read(archive));
            } catch (IOException | InterruptedException | RuntimeException e) {
                context.cleanupPhase(LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.removingWorkspace"));
                try {
                    context.cleanupPreservingCancellation(() -> deleteOwnedTree(staging));
                } catch (Exception cleanup) {
                    e.addSuppressed(cleanup);
                }
                try {
                    context.checkpoint();
                } catch (org.megamek.launcher.operation.OperationCancelledException cancelled) {
                    cancelled.addSuppressed(e);
                    throw cancelled;
                }
                throw e;
            }
        }
    }

    /**
     * Rechecks current release metadata and the retained compressed bytes, then extracts a fresh
     * Apply payload. The preview extraction is never treated as write authority.
     */
    public Path revalidateAndExtract(OfficialRepository repository, String tag,
                                     Workspace workspace, ExpectedAsset expected,
                                     PrintStream progress)
            throws IOException, InterruptedException {
        return revalidateAndExtract(repository, tag, workspace, expected, progress,
                OperationContext.none(OperationType.UPDATE_APPLY));
    }

    public Path revalidateAndExtract(OfficialRepository repository, String tag,
                                     Workspace workspace, ExpectedAsset expected,
                                     PrintStream progress, OperationContext context)
            throws IOException, InterruptedException {
        Objects.requireNonNull(workspace, "workspace");
        context.phase(OperationPhase.PREPARE_INSTALL,
                LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.refreshingMetadata"));
        ReleaseCatalog.Release freshRelease = catalog.exact(repository, tag);
        ReleaseCatalog.Asset freshAsset = resolveExpectedAsset(freshRelease,
                catalog.selectInstallAsset(repository, freshRelease), expected);
        if (!workspace.release().tag().equals(tag)
                || !workspace.release().id().equals(freshRelease.id())
                || !sameTransferMetadata(workspace.asset(), freshAsset)) {
            throw new IOException("target release or asset metadata changed; restart the update "
                    + "attempt (the retained package was not applied)");
        }
        context.phase(OperationPhase.PREPARE_INSTALL,
                LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.reverifyingPackage"));
        workspace.verifyArchive(expected, context);
        progress.printf("REUSING already-downloaded %,d byte package; no second package download%n",
                freshAsset.size());
        // Apply never uses the inspection copy, so free its space before unpacking again. A
        // failure here is left for the workspace's own cleanup to report.
        try {
            workspace.discardInspectionCopy();
        } catch (IOException retained) {
            progress.println("Inspection copy kept until cleanup: " + retained.getMessage());
        }
        context.phase(OperationPhase.PREPARE_INSTALL,
                LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.extractingRetained"));
        Path extracted = extractor.extract(workspace.archive, workspace.staging.resolve("apply-expanded"),
                context, OperationPhase.PREPARE_INSTALL);
        requireSuiteProductVersion(repository, tag, extracted, expected);
        return extracted;
    }

    private static void requireSuiteProductVersion(OfficialRepository repository, String tag,
                                                   Path extracted, ExpectedAsset expected) throws IOException {
        if (expected == null || !expected.suiteRecord()) return;
        var inspection = new org.megamek.launcher.onboarding.InstallationInspector().inspect(extracted);
        var product = inspection.products().stream()
                .filter(candidate -> candidate.key().equals(repository.requiredProduct())).findFirst();
        var version = product.flatMap(candidate -> VersionIdentity.fromExact(candidate.build()));
        if (version.isEmpty() || !version.equals(VersionIdentity.fromExact(tag))) {
            throw new IOException("suite archive primary product version differs from its record");
        }
    }

    private PackageDigest.Sha256 download(
                          OfficialRepository repository, String tag, ReleaseCatalog.Asset asset,
                          Path output, PrintStream progress, OperationContext context)
            throws IOException, InterruptedException {
        ReleaseCatalog.validateInitialAssetUri(repository, tag, asset);
        // Only a published digest can prove that bytes joined from several responses are the
        // release's bytes. Without one, the computed digest must come from one whole body, so an
        // interrupted transfer starts again from the first byte.
        boolean resumable = asset.publishedDigest().orElse(null)
                instanceof PackageDigest.ValidPublished;
        MessageDigest digest = sha256();
        long count;
        context.phase(OperationPhase.DOWNLOAD, LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.connecting"));
        try (FileChannel file = FileChannel.open(output, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            List<IOException> interruptions = new ArrayList<>();
            long furthest = 0;
            while (true) {
                try {
                    transfer(asset, file, digest, context);
                    count = file.position();
                    break;
                } catch (TransferInterruptedException interrupted) {
                    IOException cause = interrupted.original();
                    long reached = file.position();
                    // Every byte arrived and only the end of the stream failed: asking for the
                    // rest would be an unsatisfiable range, and the published digest decides.
                    if (resumable && reached == asset.size()) {
                        count = reached;
                        break;
                    }
                    // Only getting further than ever before renews the retries; a transfer that
                    // restarts and fails at the same place again must still run out of them.
                    if (reached > furthest) {
                        furthest = reached;
                        interruptions.clear();
                    }
                    if (interruptions.size() >= RETRY_DELAYS.size()) {
                        for (IOException earlier : interruptions) cause.addSuppressed(earlier);
                        throw cause;
                    }
                    interruptions.add(cause);
                    Duration delay = RETRY_DELAYS.get(interruptions.size() - 1);
                    progress.printf("RETRYING interrupted download at %,d of %,d bytes in %d s "
                                    + "(retry %d of %d, %s): %s%n", reached, asset.size(),
                            delay.toSeconds(), interruptions.size(), RETRY_DELAYS.size(),
                            resumable ? "resuming" : "restarting",
                            SanitizedErrors.text(cause.getMessage()));
                    if (!resumable) restart(file, digest);
                    context.phase(OperationPhase.DOWNLOAD, LocalizedText.of(BUNDLE,
                            "VerifiedPackageFetcher.retrying", String.valueOf(interruptions.size()),
                            String.valueOf(RETRY_DELAYS.size())));
                    try {
                        pause.pause(delay);
                    } catch (InterruptedException stopped) {
                        context.checkpoint();
                        throw stopped;
                    }
                }
            }
        }
        if (count != asset.size()) {
            throw new IOException("truncated download: expected " + asset.size()
                    + " bytes, received " + count);
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        PackageDigest.Sha256 resolved = verifyDigest(asset, actual);
        context.progress(OperationPhase.VERIFY, count, count, ProgressUnit.BYTES,
                LocalizedText.of(BUNDLE, "VerifiedPackageFetcher.packageVerified"));
        progress.printf("VERIFIED %,d bytes SHA-256 %s%n", count, actual);
        return resolved;
    }

    /**
     * Requests the package from the file's current end and appends what arrives, feeding the same
     * digest. A source that ignores the range request sends the whole package, which replaces the
     * partial file.
     */
    private void transfer(ReleaseCatalog.Asset asset, FileChannel file, MessageDigest digest,
                          OperationContext context) throws IOException, InterruptedException {
        long offset = file.position();
        try (ReleaseTransport.Response response = openDownload(asset.url(), context, offset)) {
            if (response.status() == 206) {
                requireContinuation(response, asset, offset);
            } else {
                requireContentLength(response, asset);
                if (offset > 0) restart(file, digest);
            }
            long count = file.position();
            try (OperationContext.ResourceRegistration ignored = context.interruptible(response);
                 var input = new DigestInputStream(response.body(), digest)) {
                byte[] buffer = new byte[128 * 1024];
                while (true) {
                    context.checkpoint();
                    int read;
                    try {
                        read = input.read(buffer);
                    } catch (IOException error) {
                        context.checkpoint();
                        if (Thread.currentThread().isInterrupted()) throw error;
                        throw new TransferInterruptedException(error);
                    }
                    if (read < 0) break;
                    if (read == 0) continue;
                    if (count > asset.size() - read) {
                        throw new IOException("download exceeds release metadata size");
                    }
                    ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, read);
                    while (bytes.hasRemaining()) file.write(bytes);
                    count += read;
                    context.progress(OperationPhase.DOWNLOAD, count, asset.size(),
                            ProgressUnit.BYTES, LocalizedText.of(BUNDLE,
                        "VerifiedPackageFetcher.downloaded", String.valueOf(count),
                        String.valueOf(asset.size())));
                }
            }
        }
    }

    private static void restart(FileChannel file, MessageDigest digest) throws IOException {
        file.truncate(0);
        file.position(0);
        digest.reset();
    }

    /** A network failure that a new request may get past, unlike a failed integrity check. */
    private static final class TransferInterruptedException extends IOException {
        private TransferInterruptedException(IOException cause) {
            super(cause.getMessage(), cause);
        }

        private IOException original() {
            return (IOException) getCause();
        }
    }

    private void requireSpace(Path folder, long packageSize) throws IOException {
        long required = packageSize > Long.MAX_VALUE / SPACE_PER_PACKAGE_BYTE
                ? Long.MAX_VALUE : packageSize * SPACE_PER_PACKAGE_BYTE;
        long available;
        try {
            available = space.usableSpace(folder);
        } catch (IOException unknown) {
            // Some drives cannot report free space; the download then fails as before if full.
            return;
        }
        if (available < required) throw new NotEnoughSpaceException(folder, required, available);
    }

    private static Path createOwnedStaging(Path parent, String prefix) throws IOException {
        requireRealDirectory(parent);
        for (int attempt = 0; attempt < 10; attempt++) {
            Path candidate = parent.resolve(prefix + UUID.randomUUID());
            try {
                return Files.createDirectory(candidate);
            } catch (FileAlreadyExistsException ignored) {
                // Retry with another random create-new name.
            }
        }
        throw new IOException("could not create private package staging directory");
    }

    public static void requireRealDirectory(Path directory) throws IOException {
        StrictPathSafety.requireDirectory(directory, "working directory");
    }

    static void deleteOwnedTree(Path root) throws IOException {
        StrictPathSafety.deleteOwnedTree(root, "refusing cleanup of unexpected staging link/type: ");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void requireExpected(ReleaseCatalog.Asset asset, ExpectedAsset expected)
            throws IOException {
        if (expected == null) return;
        boolean identityChanged = expected.name() != null && !asset.name().equals(expected.name())
                || asset.size() != expected.size()
                || expected.url() != null && !asset.url().equals(expected.url());
        boolean digestChanged = false;
        if (expected.publishedDigest().isPresent()) {
            PackageDigest.Published current = asset.publishedDigest().orElse(null);
            digestChanged = !(current instanceof PackageDigest.ValidPublished valid)
                    || !valid.value().hex().equals(
                    expected.publishedDigest().get().value().hex());
        }
        // A plan which quoted absence may adopt a newly published valid digest at this exact
        // pre-transfer refresh. Malformed metadata was already rejected by catalog selection.
        if (identityChanged || digestChanged) {
            throw new IOException("target asset name, URL, size, or digest changed since explicit "
                    + "consent; restart the update attempt");
        }
    }

    private static ReleaseCatalog.Asset resolveExpectedAsset(ReleaseCatalog.Release release,
                                                              ReleaseCatalog.Asset asset,
                                                              ExpectedAsset expected) throws IOException {
        if (expected != null && expected.suiteRecord()) {
            if (!release.id().equals(expected.releaseId()) || !asset.id().equals(expected.assetId())
                    || !asset.state().orElse("").equals("uploaded")) {
                throw new IOException("suite release or asset ID/state changed since consent");
            }
            // The suite record publishes a mandatory digest even if GitHub's digest field is absent.
            if (asset.publishedDigest().isEmpty()) {
                asset = new ReleaseCatalog.Asset(asset.name(), asset.size(),
                        java.util.Optional.of(expected.publishedDigest().orElseThrow()),
                        asset.url(), asset.id(), asset.state());
            }
        }
        requireExpected(asset, expected);
        return asset;
    }

    private static boolean sameTransferMetadata(ReleaseCatalog.Asset first,
                                                ReleaseCatalog.Asset second) {
        return first.name().equals(second.name())
                && first.size() == second.size()
                && first.url().equals(second.url())
                && first.id().equals(second.id())
                && first.state().equals(second.state())
                && first.publishedDigest().equals(second.publishedDigest());
    }

    public static final class Workspace implements AutoCloseable {
        private final Path staging;
        private final Path archive;
        private final Path extracted;
        private final ReleaseCatalog.Release release;
        private final ReleaseCatalog.Asset asset;
        private final PackageDigest.Sha256 resolvedDigest;
        private final FileIdentity archiveIdentity;

        private Workspace(Path staging, Path archive, Path extracted,
                          ReleaseCatalog.Release release, ReleaseCatalog.Asset asset,
                          PackageDigest.Sha256 resolvedDigest, FileIdentity archiveIdentity) {
            this.staging = staging;
            this.archive = archive;
            this.extracted = extracted;
            this.release = release;
            this.asset = asset;
            this.resolvedDigest = resolvedDigest;
            this.archiveIdentity = archiveIdentity;
        }

        public Path staging() {
            return staging;
        }

        public Path extracted() {
            return extracted;
        }

        public ReleaseCatalog.Release release() {
            return release;
        }

        public ReleaseCatalog.Asset asset() {
            return asset;
        }

        /** Authoritative identity of the exact retained bytes, published or locally computed. */
        public PackageDigest.Sha256 resolvedDigest() {
            return resolvedDigest;
        }

        private void verifyArchive(ExpectedAsset expected, OperationContext context)
                throws IOException, InterruptedException {
            requireExpected(asset, expected);
            FileIdentity before = FileIdentity.read(archive);
            if (!archiveIdentity.equals(before)) {
                throw new IOException("retained package identity changed after preparation; "
                        + "restart the update attempt");
            }
            MessageDigest digest = sha256();
            long count = 0;
            try (var input = new DigestInputStream(Files.newInputStream(archive), digest)) {
                byte[] buffer = new byte[128 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    context.checkpoint();
                    if (read == 0) continue;
                    if (count > asset.size() - read) {
                        throw new IOException("retained package exceeds consented size");
                    }
                    count += read;
                    context.progress(OperationPhase.PREPARE_INSTALL, count, asset.size(),
                            ProgressUnit.BYTES, LocalizedText.of(BUNDLE,
                        "VerifiedPackageFetcher.reverified", String.valueOf(count),
                        String.valueOf(asset.size())));
                }
            }
            FileIdentity after = FileIdentity.read(archive);
            if (!before.equals(after)) {
                throw new IOException("retained package changed while it was being verified");
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (count != asset.size() || !actual.equals(resolvedDigest.hex())) {
                throw new IOException("retained package no longer matches consented size/SHA-256");
            }
        }

        /** Deletes the whole inspection folder, starting from the staging folder this owns. */
        private void discardInspectionCopy() throws IOException {
            requireRealDirectory(staging);
            deleteOwnedTree(staging.resolve("expanded"));
        }

        @Override
        public void close() throws IOException {
            deleteOwnedTree(staging);
        }
    }

    private record FileIdentity(long size, FileTime lastModified, Object fileKey) {
        static FileIdentity read(Path archive) throws IOException {
            BasicFileAttributes attrs = Files.readAttributes(archive, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("retained package must be an ordinary file");
            }
            return new FileIdentity(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey());
        }
    }

    public record ExpectedAsset(String name, long size,
                                java.util.Optional<PackageDigest.ValidPublished> publishedDigest,
                                URI url, java.util.OptionalLong releaseId,
                                java.util.OptionalLong assetId) {
        public ExpectedAsset {
            publishedDigest = publishedDigest == null
                    ? java.util.Optional.empty() : publishedDigest;
            Objects.requireNonNull(releaseId, "releaseId");
            Objects.requireNonNull(assetId, "assetId");
            if (releaseId.isPresent() != assetId.isPresent()
                    || releaseId.isPresent() && (releaseId.getAsLong() <= 0
                    || assetId.getAsLong() <= 0 || publishedDigest.isEmpty())) {
                throw new IllegalArgumentException("suite asset requires positive IDs and a SHA-256");
            }
        }

        public ExpectedAsset(String name, long size,
                             java.util.Optional<PackageDigest.ValidPublished> publishedDigest,
                             URI url) {
            this(name, size, publishedDigest, url, java.util.OptionalLong.empty(),
                    java.util.OptionalLong.empty());
        }

        public boolean suiteRecord() {
            return releaseId.isPresent();
        }

        public static ExpectedAsset fromSuite(ReleaseCatalog.Release release,
                                               ReleaseCatalog.Asset asset) throws IOException {
            if (release.id().isEmpty() || asset.id().isEmpty()
                    || !(asset.publishedDigest().orElse(null) instanceof PackageDigest.ValidPublished digest)) {
                throw new IOException("complete suite release IDs and published digest are required");
            }
            return new ExpectedAsset(asset.name(), asset.size(), java.util.Optional.of(digest),
                    asset.url(), release.id(), asset.id());
        }

        public String digest() {
            return publishedDigest.map(PackageDigest.ValidPublished::raw).orElse(null);
        }

        public ExpectedAsset(String name, long size, String digest, URI url) {
            this(name, size, PackageDigest.expectedPublished(digest), url);
        }

        public ExpectedAsset(String name, long size, String digest) {
            this(name, size, digest, null);
        }

        public ExpectedAsset(long size, String digest) {
            this(null, size, digest, null);
        }
    }
}
