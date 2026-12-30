package id.tenwh.photos;

import android.Manifest.permission;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.ContactsContract.*;
import android.provider.ContactsContract.CommonDataKinds.*;
import android.util.Log;
import android.widget.TextView;
import java.io.*;
import java.util.*;

public final class Main extends Activity {
    private TextView view;
    private ContentResolver r;
    private final String[] permissions = {permission.READ_CONTACTS, permission.WRITE_CONTACTS};
    private boolean allowed() {
        for (String p : permissions) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }
    private void report(String text) {
        Log.i("WHBENCH", "WHBENCH " + text);
        if (text.startsWith("FINISHED") || text.startsWith("FAILED")) Log.i("Suite", "done");
        runOnUiThread(() -> view.setText(text));
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        view = new TextView(this); view.setTextSize(20); setContentView(view);
        r = getContentResolver();
        if (allowed()) start();
        else { report("Allow contacts in a fresh test profile to create and remove sample photos."); requestPermissions(permissions, 1); }
    }
    @Override public void onRequestPermissionsResult(int code, String[] names, int[] result) {
        if (allowed()) start(); else report("FAILED permissions");
    }
    private static void require(boolean value, String why) { if (!value) throw new AssertionError(why); }
    private void start() {
        new Thread(() -> {
            try {
                byte[] png = image();
                report("PNG " + png.length);
                run(1, 0, png);
                run(12, 24, png);
                run(64, 32, png);
                report("FINISHED");
            } catch (Throwable t) { report("FAILED " + t + " " + Arrays.toString(t.getStackTrace())); }
        }, "photos").start();
    }
    private byte[] image() {
        int side = 160;
        int[] pixels = new int[side * side]; Random random = new Random(85);
        for (int i = 0; i < pixels.length; i++) pixels[i] = random.nextInt() | 0xff000000;
        Bitmap b = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        require(b.compress(Bitmap.CompressFormat.PNG, 100, bytes) && bytes.size() > 40000, "need a full-size photo");
        b.recycle(); return bytes.toByteArray();
    }
    private Uri file(Uri row) {
        try (Cursor c = r.query(row, new String[]{Photo.PHOTO_FILE_ID}, null, null, null)) {
            require(c.moveToFirst() && !c.isNull(0), "missing photo id");
            return ContentUris.withAppendedId(DisplayPhoto.CONTENT_URI, c.getLong(0));
        }
    }
    private byte[] bytes(Uri uri) throws IOException {
        try (InputStream input = r.openInputStream(uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = input.read(buf)) > 0) out.write(buf, 0, n);
            require(out.size() > 0, "empty photo"); return out.toByteArray();
        }
    }
    private void gone(Uri uri) throws IOException {
        try (InputStream i = r.openInputStream(uri)) { throw new AssertionError("still readable " + uri); }
        catch (FileNotFoundException expected) { }
    }
    private void run(int count, int notes, byte[] png) throws Exception {
        ArrayList<Long> ids = new ArrayList<>();
        Uri[] rows = new Uri[count], files = new Uri[count];
        ContentValues photo = new ContentValues(); photo.put(Photo.PHOTO, png);
        try {
            for (int i = 0; i < count; i++) {
                ContentValues raw = new ContentValues();
                raw.putNull(RawContacts.ACCOUNT_TYPE); raw.putNull(RawContacts.ACCOUNT_NAME);
                long id = ContentUris.parseId(r.insert(RawContacts.CONTENT_URI, raw)); ids.add(id);
                ContentValues item = new ContentValues(photo); item.put(Data.RAW_CONTACT_ID, id); item.put(Data.MIMETYPE, Photo.CONTENT_ITEM_TYPE);
                rows[i] = r.insert(Data.CONTENT_URI, item); files[i] = file(rows[i]);
            }
            require(new HashSet<>(Arrays.asList(files)).size() == count, "file collision");
            if (notes != 0) {
                ContentValues[] data = new ContentValues[count * notes];
                for (int i=0;i<data.length;i++) {
                    ContentValues v = new ContentValues(); v.put(Data.RAW_CONTACT_ID, ids.get(i % count)); v.put(Data.MIMETYPE, Note.CONTENT_ITEM_TYPE); v.put(Note.NOTE, "sample " + i);
                    data[i] = v;
                }
                require(r.bulkInsert(Data.CONTENT_URI, data) == data.length, "notes");
            }
            byte[] expected = bytes(files[0]);
            report("READY contacts=" + count + " photos=" + count + " notes=" + count * notes);
            long[] times = new long[7];
            for (int i = -1; i < times.length; i++) {
                ContentValues flag = new ContentValues(); flag.put(Data.IS_PRIMARY, i & 1);
                long start = System.nanoTime();
                require(r.update(rows[0], flag, null, null) == 1, "update");
                if (i >= 0) times[i] = System.nanoTime() - start;
            }
            Arrays.sort(times);
            report("UPDATED photos=" + count + " median_us=" + times[3] / 1000 + " ns=" + Arrays.toString(times));
            Uri old = files[0];
            long start = System.nanoTime();
            require(r.update(rows[0], photo, null, null) == 1, "replacing photo");
            long replace = System.nanoTime() - start;
            files[0] = file(rows[0]); require(!files[0].equals(old), "same file after replacement"); gone(old);
            require(Arrays.equals(bytes(files[0]), expected), "replacement bytes");
            start = System.nanoTime();
            require(r.delete(rows[0], null, null) == 1, "deleting photo");
            long delete = System.nanoTime() - start; gone(files[0]);
            for (int i=1;i<count;i++) require(Arrays.equals(bytes(files[i]), expected), "survivor " + i);
            report("VERIFIED contacts=" + count + " replaced_us=" + replace / 1000 + " removed_us=" + delete / 1000 + " kept=" + (count - 1));
        } finally {
            for (Long id : ids) require(r.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id), null, null) == 1, "cleanup");
        }
        for (Uri f : files) gone(f);
    }
}
