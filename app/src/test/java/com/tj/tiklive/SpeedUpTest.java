package com.tj.tiklive;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** SpeedUp asks Android to compile only where it is needed, once per install, and never without end. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class)
public class SpeedUpTest {
    private Context app;
    private SharedPreferences prefs;
    private long installed;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        app.getApplicationInfo().flags &= ~ApplicationInfo.FLAG_DEBUGGABLE; // as a release build
        prefs = app.getSharedPreferences("speedup", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        installed = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
    }

    /** An APK with a dex file of dexKb and, unless 0, Android's machine code of odexKb beside it. */
    private void install(int dexKb, int odexKb) throws IOException {
        File dir = new File(app.getCacheDir(), "app" + System.nanoTime());
        File oat = new File(dir, "oat/arm");
        assertTrue(oat.mkdirs());
        File apk = new File(dir, "base.apk");
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(apk))) {
            z.putNextEntry(new ZipEntry("classes.dex"));
            z.write(new byte[dexKb * 1024]);
            z.closeEntry();
        }
        if (odexKb > 0) {
            try (FileOutputStream o = new FileOutputStream(new File(oat, "base.odex"))) {
                o.write(new byte[odexKb * 1024]);
            }
        }
        app.getApplicationInfo().sourceDir = apk.getPath();
    }

    @Test
    public void anInstallIsCompiledOnceAndTheNextOneAgain() throws IOException {
        install(1000, 3000);
        assertTrue("a new install", SpeedUp.needed(app));
        assertFalse("the installer compiled it: this process is fast already", SpeedUp.run(app));
        assertFalse("known from now on", SpeedUp.needed(app));
        prefs.edit().putLong("done", installed - 1).commit();
        assertTrue("another install", SpeedUp.needed(app));
    }

    @Test
    public void whenAndroidWillNotItIsTriedThreeTimesAndLeftAlone() throws IOException {
        install(1000, 40); // what Android always keeps: a few percent, no machine code of the app
        for (int i = 0; i < 3; i++) {
            assertTrue("try " + i, SpeedUp.needed(app));
            assertFalse(SpeedUp.run(app)); // there is no /system/bin/cmd here
        }
        assertFalse(SpeedUp.needed(app));
        assertTrue(SpeedUp.status(app), SpeedUp.status(app).contains("not compiled yet"));
    }

    @Test
    @Config(sdk = 34)
    public void newerAndroidDoesItWhileItInstalls() {
        assertFalse(SpeedUp.needed(app));
    }

    @Test
    public void aTestBuildIsLeftAlone() {
        app.getApplicationInfo().flags |= ApplicationInfo.FLAG_DEBUGGABLE;
        assertFalse(SpeedUp.needed(app));
    }

    @Test
    public void theStatusSaysHowMuchMachineCodeThereIs() throws IOException {
        install(1000, 3072);
        assertTrue(SpeedUp.status(app), SpeedUp.status(app).contains("3.0 MB"));
    }
}
