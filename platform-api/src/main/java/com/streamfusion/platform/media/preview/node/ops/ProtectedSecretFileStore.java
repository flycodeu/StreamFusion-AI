package com.streamfusion.platform.media.preview.node.ops;

import com.streamfusion.platform.media.preview.PreviewFailure;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Encapsulates POSIX and Windows ACL private credential file creation and ownership checks. */
public final class ProtectedSecretFileStore {
    private ProtectedSecretFileStore() {}

    public static void writeProtectedSecret(Path path, String token) {
        try {
            if (Files.getFileStore(path.getParent()).supportsFileAttributeView("posix")) {
                try (var output =
                        Files.newByteChannel(
                                path,
                                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------")))) {
                    writeFully(output, token);
                }
            } else if (Files.getFileStore(path.getParent()).supportsFileAttributeView("acl")) {
                // The directory can be provisioned by an administrator; the JVM account must own
                // the new secret so it can read it after the create-time ACL is applied.
                var owner =
                        path.getFileSystem()
                                .getUserPrincipalLookupService()
                                .lookupPrincipalByName(System.getProperty("user.name"));
                var ownerOnly =
                        AclEntry.newBuilder()
                                .setType(AclEntryType.ALLOW)
                                .setPrincipal(owner)
                                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                                .build();
                var acl =
                        new FileAttribute<List<AclEntry>>() {
                            public String name() {
                                return "acl:acl";
                            }

                            public List<AclEntry> value() {
                                return List.of(ownerOnly);
                            }
                        };
                try (var output =
                        Files.newByteChannel(
                                path,
                                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                                acl)) {
                    writeFully(output, token);
                }
            } else {
                throw new IllegalStateException("No protected file permissions available");
            }
        } catch (FileAlreadyExistsException existing) {
            throw new PreviewFailure("NODE_ALREADY_REGISTERED");
        } catch (Exception invalid) {
            try {
                Files.deleteIfExists(path);
            } catch (Exception ignored) {
            }
            throw new PreviewFailure("NODE_CREDENTIAL_WRITE_FAILED");
        }
    }

    public static void requireProtectedAccess(Path path, boolean tokenFile) throws Exception {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            var permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
            if (permissions.stream()
                    .anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_")))
                throw new IllegalArgumentException();
        } else if (Files.getFileStore(path).supportsFileAttributeView("acl")) {
            var view =
                    Files.getFileAttributeView(
                            path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var current =
                    path.getFileSystem()
                            .getUserPrincipalLookupService()
                            .lookupPrincipalByName(System.getProperty("user.name"));
            if (view == null || !Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(current))
                throw new IllegalArgumentException();
            boolean currentCanAccess = false;
            for (AclEntry entry : view.getAcl()) {
                if (entry.type() != AclEntryType.ALLOW) continue;
                if (!entry.principal().equals(current)) throw new IllegalArgumentException();
                currentCanAccess |=
                        entry.permissions()
                                .contains(
                                        tokenFile
                                                ? AclEntryPermission.READ_DATA
                                                : AclEntryPermission.ADD_FILE);
            }
            if (!currentCanAccess) throw new IllegalArgumentException();
        } else {
            throw new IllegalArgumentException();
        }
    }

    private static void writeFully(SeekableByteChannel output, String token) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap((token + "\n").getBytes(StandardCharsets.US_ASCII));
        while (bytes.hasRemaining()) output.write(bytes);
    }
}
