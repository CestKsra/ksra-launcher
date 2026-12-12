package me.ksra.launcher;

import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Draws the home screen off-device so the layout can be looked at before it ships.
 * Runs on the JVM with Robolectric's native graphics: real Skia, real text metrics.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w360dp-h800dp-xhdpi")
public class ScreenshotTest {

    private static final String[] NAMES = {
            "Adobe Acrobat", "Amazon Shopping", "Ana Vodafone", "AntennaPod", "Authenticator",
            "Bosta", "CalcES", "Calendar", "Camera", "Chrome", "Discord", "Drive",
            "Facebook", "Files", "Gallery", "Gmail", "Google", "Instagram", "Maps",
            "Messages", "Music", "Notes", "Phone", "Photos", "Play Store", "Settings",
            "Spotify", "Telegram", "TikTok", "WhatsApp", "YouTube", "Zoom"
    };

    private static final String[] FAVORITES = {"WhatsApp", "Instagram", "Spotify", "TikTok"};

    @Test
    public void renderDark() throws Exception {
        render(2, out("render-v12-dark.png"));
    }

    @Test
    public void renderLight() throws Exception {
        render(1, out("render-v12-light.png"));
    }

    private static String out(String name) {
        String dir = System.getProperty("ksra.render.dir", "/downloads");
        java.io.File d = new java.io.File(dir);
        if (!d.exists()) {
            d.mkdirs();
        }
        return new java.io.File(d, name).getAbsolutePath();
    }

    private void render(int theme, String outPath) throws Exception {
        Context ctx = RuntimeEnvironment.getApplication();
        List<MainActivity.App> apps = new ArrayList<>();
        Map<String, Drawable> icons = new HashMap<>();
        HashSet<String> favs = new HashSet<>();
        for (String name : NAMES) {
            String pkg = "com.example." + name.toLowerCase().replace(" ", "");
            apps.add(new MainActivity.App(name, pkg, new ComponentName(pkg, "Main")));
            if (Arrays.asList(FAVORITES).contains(name)) {
                favs.add(pkg);
                icons.put(pkg, tile(name));
            }
        }
        ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
                .putStringSet("favorites", favs)
                .putInt("theme", theme)
                .commit();

        MainActivity.TEST_APPS = apps;
        MainActivity.TEST_ICONS = icons;

        Activity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        shadowOf(Looper.getMainLooper()).idle();
        Thread.sleep(400);
        shadowOf(Looper.getMainLooper()).idle();

        View decor = activity.getWindow().getDecorView();
        int w = 720;
        int h = 1600;
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);

        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        // stand-in wallpaper: the device supplies the real one behind a transparent window
        android.graphics.LinearGradient wallpaper = new android.graphics.LinearGradient(
                0, 0, 0, h, Color.rgb(46, 42, 56), Color.rgb(18, 18, 22),
                android.graphics.Shader.TileMode.CLAMP);
        Paint bg = new Paint();
        bg.setShader(wallpaper);
        canvas.drawRect(0, 0, w, h, bg);
        decor.draw(canvas);

        File file = new File(outPath);
        FileOutputStream fos = new FileOutputStream(file);
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos);
        fos.close();
        System.out.println("wrote " + file.getAbsolutePath() + " " + file.length() + " bytes");
    }

    /** A stand-in app icon: coloured rounded tile with the first letter. */
    private Drawable tile(String label) {
        int size = 144;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFF2E7D5B);
        c.drawRoundRect(new RectF(0, 0, size, size), 34, 34, p);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(Color.WHITE);
        t.setTextSize(64);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setTextAlign(Paint.Align.CENTER);
        c.drawText(label.substring(0, 1), size / 2f, size / 2f + 22, t);
        return new BitmapDrawable(RuntimeEnvironment.getApplication().getResources(), bmp);
    }
}
