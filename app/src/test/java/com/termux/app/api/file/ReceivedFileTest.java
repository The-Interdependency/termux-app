package com.termux.app.api.file;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotLinkException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = ReceivedFileTest.HostOs.class)
public class ReceivedFileTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private final byte[] bytes = {0, -1, 9, 13, 10, 0, 42};

    @Test public void sharesOpaqueStreamWhoseDestinationIsTheOriginalThroughDirectoryLink() throws IOException {
        Path storage = folder.newFolder("storage").toPath();
        Path alias = Files.createSymbolicLink(folder.getRoot().toPath().resolve("downloads"), storage);
        Path original = Files.write(storage.resolve("example"), bytes);
        ReceivedFile.save(ReceivedFile.openOnSave(
            () -> new FilterInputStream(Files.newInputStream(original)) {}), alias.resolve("example").toFile());
        assertArrayEquals(bytes, Files.readAllBytes(original));
        assertArrayEquals(new String[]{"example"}, storage.toFile().list());
        assertTrue(Files.isSymbolicLink(alias));
    }

    @Test public void followsBothExistingAndDanglingFileLinks() throws IOException {
        Path root = folder.getRoot().toPath();
        Path target = root.resolve("target");
        Path link = Files.createSymbolicLink(root.resolve("link"), target.getFileName());
        ReceivedFile.save(out -> out.write(bytes), link.toFile());
        assertTrue(Files.isSymbolicLink(link));
        assertArrayEquals(bytes, Files.readAllBytes(target));
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rwxr-x---"));
        ReceivedFile.save(out -> {}, link.toFile());
        assertTrue(Files.isSymbolicLink(link));
        assertEquals(0, Files.size(target));
        assertEquals("rwxr-x---", PosixFilePermissions.toString(Files.getPosixFilePermissions(target)));
    }

    @Test public void failedSourceKeepsDestinationAndRemovesPartialStagingFile() throws IOException {
        Path target = Files.write(folder.newFile("target").toPath(), bytes);
        assertThrows(IOException.class, () -> ReceivedFile.save(out -> {
            out.write(99);
            throw new IOException("provider failed");
        }, target.toFile()));
        assertArrayEquals(bytes, Files.readAllBytes(target));
        assertArrayEquals(new String[]{"target"}, folder.getRoot().list());
    }

    @Test public void providerIsOpenedOnSaveAndClosedBeforeReplacingDestination() throws IOException {
        Path target = Files.write(folder.newFile("target").toPath(), bytes);
        int[] calls = {0, 0};
        ReceivedFile.Source source = ReceivedFile.openOnSave(() -> {
            calls[0]++;
            return new ByteArrayInputStream(new byte[]{77}) {
                @Override public void close() throws IOException {
                    calls[1]++;
                    throw new IOException("provider failed on close");
                }
            };
        });
        assertArrayEquals(new int[]{0, 0}, calls);
        assertThrows(IOException.class, () -> ReceivedFile.save(source, target.toFile()));
        assertArrayEquals(new int[]{1, 1}, calls);
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    @Test public void refusesReadOnlyDestination() throws IOException {
        Path target = Files.write(folder.newFile("target").toPath(), bytes);
        Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("r--r--r--"));
        org.junit.Assume.assumeFalse("Privileged process can still write", target.toFile().canWrite());
        assertThrows(IOException.class, () -> ReceivedFile.save(out -> out.write(11), target.toFile()));
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    @Test public void commitFailureKeepsNewDestinationAndCleansUp() throws IOException {
        File target = new File(folder.getRoot(), "target");
        assertThrows(IOException.class, () -> ReceivedFile.save(out -> {
            out.write(bytes);
            Files.createDirectory(target.toPath());
        }, target));
        assertTrue(target.isDirectory());
        assertArrayEquals(new String[]{"target"}, folder.getRoot().list());
    }

    @Test public void preservesUnresolvableDestinationParents() throws IOException {
        Path target = Files.write(folder.newFile("target").toPath(), bytes);
        File invalid = new File(folder.getRoot(), "missing/../target");
        assertThrows(IOException.class, () -> ReceivedFile.save(out -> out.write(1), invalid));
        assertArrayEquals(bytes, Files.readAllBytes(target));
    }

    // Robolectric 4.10 does not emulate readlink, chmod or permission bits in stat.
    // Delegate the four Android calls to the host filesystem; the copy and rename run unchanged.
    @Implements(Os.class)
    public static class HostOs {
        @Implementation public static String readlink(String path) throws ErrnoException {
            try {
                return Files.readSymbolicLink(Paths.get(path)).toString();
            } catch (NoSuchFileException e) {
                throw new ErrnoException("readlink", OsConstants.ENOENT, e);
            } catch (NotLinkException e) {
                throw new ErrnoException("readlink", OsConstants.EINVAL, e);
            } catch (IOException e) {
                throw new ErrnoException("readlink", OsConstants.EIO, e);
            }
        }

        @Implementation public static StructStat stat(String path) throws ErrnoException {
            try {
                int mode = (int) Files.getAttribute(Paths.get(path), "unix:mode");
                return new StructStat(0, 0, mode, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            } catch (IOException e) {
                throw new ErrnoException("stat", OsConstants.EIO, e);
            }
        }

        @Implementation public static void chmod(String path, int mode) throws ErrnoException {
            try {
                Files.setAttribute(Paths.get(path), "unix:mode", mode);
            } catch (IOException e) {
                throw new ErrnoException("chmod", OsConstants.EIO, e);
            }
        }

        @Implementation public static void mkdir(String path, int mode) throws ErrnoException {
            try {
                Files.createDirectory(Paths.get(path), PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
                chmod(path, mode);
            } catch (IOException e) {
                throw new ErrnoException("mkdir", OsConstants.EIO, e);
            }
        }
    }
}
