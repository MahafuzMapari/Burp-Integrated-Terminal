package com.integratedterminal.utils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/** Writes user-exported text safely: owner-only permissions, never through a symbolic link, never silently over an existing file. */
public final class SafeFiles {
    private SafeFiles() { }

    public static void writeOwnerOnly(Path target, String text, boolean overwrite) throws IOException {
        if (Files.isSymbolicLink(target)) throw new IOException("Refusing to write through a symbolic link.");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!overwrite) throw new FileAlreadyExistsException(target.toString());
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("The target is not a regular file.");
            Files.delete(target);
        }
        Set<OpenOption> opts = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        SeekableByteChannel ch;
        try {
            ch = Files.newByteChannel(target, opts, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            ch = Files.newByteChannel(target, opts); // non-POSIX file system (Windows): default ACL of the folder applies
        }
        try (SeekableByteChannel c = ch) {
            ByteBuffer b = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (b.hasRemaining()) c.write(b);
        }
    }
}
