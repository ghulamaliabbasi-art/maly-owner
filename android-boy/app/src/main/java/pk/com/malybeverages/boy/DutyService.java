package pk.com.malybeverages.boy;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;

/**
 * Keeps sending the boy's location while he is on duty, also when the app is closed or the screen is off.
 * Android shows a "MALY Boy - on duty" notification for as long as it runs. It stops on "Duty khatam",
 * at 10 pm, or when the owner turns tracking off for this boy.
 */
public class DutyService extends Service implements LocationListener {
    static final String PREF = "duty", CH = "duty";
    static final long EVERY_MS = 30_000, SEND_MS = 60_000;
    static final float MIN_M = 40f;

    HandlerThread thread;
    Handler bg;
    LocationManager lm;
    Location last;
    long lastAt;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREF, MODE_PRIVATE); }

    static void start(Context c, String cfg) {
        prefs(c).edit().putString("cfg", cfg).putLong("since", System.currentTimeMillis()).apply();
        Intent i = new Intent(c, DutyService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    static void stop(Context c) {
        prefs(c).edit().remove("cfg").apply();
        c.stopService(new Intent(c, DutyService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("duty");
        thread.start();
        bg = new Handler(thread.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (prefs(this).getString("cfg", null) == null) { stopSelf(); return START_NOT_STICKY; }
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        else startForeground(7, n);
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { stopSelf(); return START_NOT_STICKY; }
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        try {
            lm.removeUpdates(this);
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, EVERY_MS, MIN_M, this, thread.getLooper());
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, EVERY_MS, MIN_M, this, thread.getLooper());
        } catch (SecurityException e) { stopSelf(); return START_NOT_STICKY; }
        bg.removeCallbacksAndMessages(null);
        bg.postDelayed(this::tick, SEND_MS);
        return START_STICKY;
    }

    Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(new NotificationChannel(CH, "Duty", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CH) : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("MALY Boy · duty par")
                .setContentText("Location shop ko ja rahi hai. Band karne ke liye app me \"Duty khatam\".")
                .setOngoing(true).setContentIntent(open).build();
    }

    @Override
    public void onLocationChanged(Location l) {
        if (l == null) return;
        long now = System.currentTimeMillis();
        if (last != null && now - lastAt < EVERY_MS - 2000 && l.distanceTo(last) < MIN_M) return;
        if (last != null && l.hasAccuracy() && last.hasAccuracy() && now - lastAt < 10_000 && l.getAccuracy() > last.getAccuracy()) return;
        last = l; lastAt = now;
        try {
            JSONArray q = new JSONArray(prefs(this).getString("q", "[]"));
            JSONObject p = new JSONObject();
            p.put("t", now);
            p.put("lat", Math.round(l.getLatitude() * 1e6) / 1e6);
            p.put("lng", Math.round(l.getLongitude() * 1e6) / 1e6);
            if (l.hasAccuracy()) p.put("acc", Math.round(l.getAccuracy()));
            p.put("k", "ping");
            q.put(p);
            while (q.length() > 3000) q.remove(0);
            prefs(this).edit().putString("q", q.toString()).apply();
        } catch (Exception ignored) { }
    }

    void tick() {
        Calendar c = Calendar.getInstance();
        long since = prefs(this).getLong("since", 0);
        Calendar s = Calendar.getInstance(); s.setTimeInMillis(since);
        boolean newDay = s.get(Calendar.DAY_OF_YEAR) != c.get(Calendar.DAY_OF_YEAR);
        if (c.get(Calendar.HOUR_OF_DAY) >= 22 || newDay) { send(); stop(this); return; }
        if (!send()) { stop(this); return; }
        bg.postDelayed(this::tick, SEND_MS);
    }

    /** Sends the waiting points. Returns false when the owner has turned tracking off for this boy. */
    boolean send() {
        try {
            JSONObject cfg = new JSONObject(prefs(this).getString("cfg", "{}"));
            JSONArray q = new JSONArray(prefs(this).getString("q", "[]"));
            JSONArray batch = new JSONArray();
            for (int i = 0; i < Math.min(400, q.length()); i++) batch.put(q.get(i));
            JSONObject body = new JSONObject();
            body.put("p_boy", cfg.getInt("boy"));
            body.put("p_secret", cfg.getString("sec"));
            body.put("p_points", batch);
            HttpURLConnection h = (HttpURLConnection) new URL(cfg.getString("u") + "/rest/v1/rpc/maly_boy_track").openConnection();
            h.setConnectTimeout(15000); h.setReadTimeout(15000);
            h.setRequestMethod("POST"); h.setDoOutput(true);
            h.setRequestProperty("apikey", cfg.getString("k"));
            h.setRequestProperty("Content-Type", "application/json");
            h.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) MALY-BoyApp/1");
            try (OutputStream o = h.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            if (h.getResponseCode() != 200) return true;   // try again next minute
            String txt;
            try (InputStream in = h.getInputStream()) { java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n; while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); txt = bo.toString("UTF-8"); }
            JSONObject r = new JSONObject(txt);
            if (r.has("error")) return true;
            JSONArray rest = new JSONArray();
            JSONArray now = new JSONArray(prefs(this).getString("q", "[]"));
            for (int i = batch.length(); i < now.length(); i++) rest.put(now.get(i));
            prefs(this).edit().putString("q", rest.toString()).apply();
            return r.optBoolean("on", true);
        } catch (Exception e) {
            return true;   // no internet: the points wait on the phone
        }
    }

    @Override
    public void onDestroy() {
        try { if (lm != null) lm.removeUpdates(this); } catch (Exception ignored) { }
        bg.removeCallbacksAndMessages(null);
        thread.quitSafely();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }
}
