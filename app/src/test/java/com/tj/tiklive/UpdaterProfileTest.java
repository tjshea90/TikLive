package com.tj.tiklive;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Round 21: the update hands the new version's profile to the installer as the small zip Android 9 to 11 expect: one flat entry, primary.prof, with the very bytes of the APK's asset. */
public class UpdaterProfileTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();

    private File apk(String entry, byte[] data) throws Exception {
        File f = dir.newFile();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
            z.putNextEntry(new ZipEntry("classes.dex"));
            z.write(new byte[100]);
            z.closeEntry();
            if (entry != null) {
                z.putNextEntry(new ZipEntry(entry));
                z.write(data);
                z.closeEntry();
            }
        }
        return f;
    }

    @Test public void theProfileOfTheNewVersionIsPacked() throws Exception {
        byte[] prof = new byte[20_000];
        for (int i = 0; i < prof.length; i++) prof[i] = (byte) (i * 7);
        byte[] dm = Updater.profileOf(apk("assets/speed/primary.prof", prof));
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(dm))) {
            assertEquals("primary.prof", z.getNextEntry().getName());
            assertArrayEquals(prof, z.readAllBytes());
            assertNull(z.getNextEntry());
        }
    }

    @Test public void anOlderVersionHasNone() throws Exception {
        assertNull(Updater.profileOf(apk(null, null)));
        assertNull(Updater.profileOf(apk("assets/dexopt/baseline.prof", new byte[10])));
    }
}
