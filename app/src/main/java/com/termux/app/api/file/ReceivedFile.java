package com.termux.app.api.file;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

final class ReceivedFile {

    interface Source {
        void writeTo(OutputStream output) throws IOException;
    }

    interface OpenInput {
        InputStream open() throws IOException;
    }

    private ReceivedFile() {}

    // Defer opening until the user chooses to save, and close before publishing the file.
    static Source openOnSave(OpenInput opener) {
        return output -> {
            try (InputStream input = opener.open()) {
                copy(input, output);
            }
        };
    }

    static void copy(InputStream input, OutputStream output) throws IOException {
        if (input == null) throw new IOException("The content provider did not open the shared file");
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1)
            output.write(buffer, 0, count);
    }

    /** The shared input may reference the destination without exposing its path to Termux. */
    static void save(Source source, File destination) throws IOException {
        File target = resolveTarget(destination);
        if (target.exists() && (!target.isFile() || !target.canWrite()))
            throw new IOException("Cannot write to " + target);

        // A private staging directory keeps partial data inaccessible on filesystems with
        // Unix permissions. Creating the file normally preserves the app's umask for new files.
        File staging = new File(target.getParentFile(), ".termux-receive-" + UUID.randomUUID());
        try {
            Os.mkdir(staging.getPath(), 0700);
        } catch (ErrnoException e) {
            throw new IOException("Cannot stage received file at " + target, e);
        }

        File ready = new File(staging, "content");
        try {
            try (FileOutputStream output = new FileOutputStream(ready)) {
                source.writeTo(output);
                output.getFD().sync();
            }

            if (target.exists()) {
                if (!target.isFile() || !target.canWrite())
                    throw new IOException("Cannot write to " + target);
                int mode = Os.stat(target.getPath()).st_mode & 0777;
                if ((Os.stat(ready.getPath()).st_mode & 0777) != mode)
                    Os.chmod(ready.getPath(), mode);
            }
            if (!ready.renameTo(target))
                throw new IOException("Cannot publish received file at " + target);
        } catch (ErrnoException e) {
            throw new IOException("Cannot publish received file at " + target, e);
        } finally {
            if (ready.exists() && !ready.delete())
                Log.w("FileReceiverActivity", "Could not remove temporary file " + ready);
            if (!staging.delete())
                Log.w("FileReceiverActivity", "Could not remove temporary directory " + staging);
        }
    }

    private static File resolveTarget(File destination) throws IOException {
        File target = canonicalDestination(destination);
        // getCanonicalFile can leave a dangling final link unresolved. Follow it just as
        // opening the destination for writing would, so the newly created file is its referent.
        for (int links = 0; !target.exists(); links++) {
            try {
                String value = Os.readlink(target.getPath());
                if (links == 40) throw new IOException("Too many symbolic links at " + destination);
                File next = new File(value);
                target = canonicalDestination(next.isAbsolute() ? next : new File(target.getParentFile(), value));
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT || e.errno == OsConstants.EINVAL) break;
                throw new IOException("Cannot resolve " + destination, e);
            }
        }
        return target;
    }

    private static File canonicalDestination(File destination) throws IOException {
        File parent = destination.getAbsoluteFile().getParentFile();
        if (parent == null || !parent.isDirectory())
            throw new IOException("Destination directory does not exist for " + destination);
        return destination.getCanonicalFile();
    }
}
