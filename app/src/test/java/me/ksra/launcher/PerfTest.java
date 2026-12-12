package me.ksra.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Guards the cost of the launcher's data path. Every number here is a count of real
 * calls, so a regression (a re-query on resume, a filter that hits the package
 * manager, an unthrottled broadcast, a timer that never stops) fails the build.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w360dp-h800dp-xhdpi")
public class PerfTest {

    private static final int APP_COUNT = 120;

    private ActivityController<MainActivity> controller;

    @Before
    public void setUp() {
        List<MainActivity.App> apps = new ArrayList<>();
        for (int i = 0; i < APP_COUNT; i++) {
            String pkg = "com.example.app" + i;
            apps.add(new MainActivity.App("Application " + i, pkg, new ComponentName(pkg, "Main")));
        }
        MainActivity.TEST_APPS = apps;
        MainActivity.QUERY_COUNT = 0;
        MainActivity.REBUILD_COUNT = 0;
        MainActivity.BROADCAST_COUNT = 0;
    }

    @After
    public void tearDown() {
        MainActivity.TEST_APPS = null;
    }

    private MainActivity start() throws Exception {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        // the index is built on a worker thread; let it finish, then drain the main queue
        for (int i = 0; i < 20 && MainActivity.QUERY_COUNT == 0; i++) {
            Thread.sleep(25);
        }
        Thread.sleep(200);
        shadowOf(Looper.getMainLooper()).idle();
        return controller.get();
    }

    @Test
    public void coldStartQueriesThePackageManagerExactlyOnce() throws Exception {
        start();
        assertEquals("cold start must query the package manager once",
                1, MainActivity.QUERY_COUNT);

        // going home again, five times, must not touch the package manager
        for (int i = 0; i < 5; i++) {
            controller.pause().resume();
            shadowOf(Looper.getMainLooper()).idle();
        }
        assertEquals("resume must reuse the cached index", 1, MainActivity.QUERY_COUNT);
    }

    @Test
    public void typingNeverQueriesThePackageManager() throws Exception {
        MainActivity activity = start();
        EditText search = findSearch(activity.getWindow().getDecorView());
        assertTrue("search field must exist", search != null);

        int before = MainActivity.QUERY_COUNT;
        int rebuildsBefore = MainActivity.REBUILD_COUNT;
        String text = "";
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            text += (char) ('a' + (i % 20));
            search.setText(text);
            shadowOf(Looper.getMainLooper()).idle();
        }
        long elapsed = System.nanoTime() - start;

        assertEquals("typing must not query the package manager", before, MainActivity.QUERY_COUNT);
        int rebuilds = MainActivity.REBUILD_COUNT - rebuildsBefore;
        System.out.println("PERF keystrokes=20 rebuilds=" + rebuilds
                + " total_ms=" + (elapsed / 1_000_000.0)
                + " per_keystroke_ms=" + (elapsed / 1_000_000.0 / 20.0)
                + " apps=" + APP_COUNT);
    }

    @Test
    public void aBurstOfPackageBroadcastsCausesOneRefresh() throws Exception {
        start();
        assertEquals(1, MainActivity.QUERY_COUNT);

        for (int i = 0; i < 50; i++) {
            Intent intent = new Intent(Intent.ACTION_PACKAGE_CHANGED);
            intent.setData(Uri.parse("package:com.example.app" + i));
            RuntimeEnvironment.getApplication().sendBroadcast(intent);
        }
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("every broadcast reaches the receiver", 50, MainActivity.BROADCAST_COUNT);
        assertEquals("nothing refreshes before the debounce elapses", 1, MainActivity.QUERY_COUNT);

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2000));
        // the refresh runs the query on the worker thread, then posts the result back
        for (int i = 0; i < 20 && MainActivity.QUERY_COUNT < 2; i++) {
            Thread.sleep(25);
        }
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("50 broadcasts collapse into one refresh", 2, MainActivity.QUERY_COUNT);
    }

    @Test
    public void nothingIsScheduledWhenIdle() throws Exception {
        start();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        Duration next = shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime();
        System.out.println("PERF next_scheduled_task=" + next);
        assertTrue("idle launcher must not keep a timer running, found " + next,
                next.isZero() || next.getSeconds() > 60);
    }

    private EditText findSearch(View view) {
        if (view instanceof EditText) {
            return (EditText) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = findSearch(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
