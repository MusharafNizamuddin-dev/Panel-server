package com.cybershield.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.telephony.SmsManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/*
 * Physical Shield: the brain behind the Power Button SOS.
 *
 * The person presses the power button 3, 4 or 5 times quickly (their choice). PhysicalShieldService counts the
 * screen on/off changes and calls onSos(). Then:
 *   1. Guardians get an SMS right away: who, time, battery and a map link.
 *   2. Live location is sent every 3 minutes for 30 minutes (LiveLocationService).
 *   3. A second SMS follows with a fresher location and the area name (VoiceEmergency.followUp).
 *   4. Optional loud siren. The phone vibrates so the person knows it worked, without looking.
 * "I'm safe" (notification button or the page) stops everything and tells the guardians.
 *
 * Guardian numbers and the name shown in alerts are shared with Guardian Alert (guardian_prefs).
 * All state lives in the "physical_shield" preferences so it survives the app being closed.
 */
final class PhysicalShield {

    private PhysicalShield() { }

    static final String PREFS = "physical_shield";

    static final String ACT_SAFE = "com.cybershield.app.PS_SAFE";
    static final String ACT_STOP_ALARM = "com.cybershield.app.PS_STOP_ALARM";

    static final int RC_SAFE = 7303, RC_STOP = 7304, RC_OPEN = 7305;

    static final int N_INCIDENT = 0x5054, N_PROBLEM = 0x5057;

    static final String CH_ALERT = "physical_shield_alert";
    static final String CH_WATCH = "physical_shield_watch";
    static final String CH_INFO = "physical_shield_info";

    private static final long INCIDENT_EXPIRE_MS = 2L * 60 * 60 * 1000;
    private static final long SOS_COOLDOWN_MS = 45000L;

    /* ------------------------------------------------------------------ */
    /* Preferences and small helpers                                       */
    /* ------------------------------------------------------------------ */

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean has(Context c, String perm) {
        return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasSms(Context c) {
        return has(c, Manifest.permission.SEND_SMS);
    }

    static boolean hasLocation(Context c) {
        return has(c, Manifest.permission.ACCESS_FINE_LOCATION)
                || has(c, Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    /** "Allow all the time". Before Android 10 there is no such setting, so it counts as allowed. */
    static boolean hasBgLocation(Context c) {
        if (Build.VERSION.SDK_INT < 29) return true;
        return has(c, "android.permission.ACCESS_BACKGROUND_LOCATION");
    }

    static boolean hasNotifications(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return has(c, "android.permission.POST_NOTIFICATIONS");
    }

    static boolean batteryFree(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    static int guardianCount(Context c) {
        return GuardianAlert.list(c, "guardians").size();
    }

    static boolean sosOn(Context c) {
        return sp(c).getBoolean("sos_on", false);
    }

    /** How many power button presses start the SOS: 3, 4 or 5 (default 5). */
    static int presses(Context c) {
        int p = sp(c).getInt("presses", 5);
        return p < 3 || p > 5 ? 5 : p;
    }

    /** The siren is off unless the person turns it on, so the SOS is silent by default. */
    static boolean alarmEnabled(Context c) {
        return sp(c).getBoolean("alarm_on", false);
    }

    /** Null when the phone is ready to protect, otherwise a short code the page turns into plain words. */
    static String readiness(Context c) {
        if (guardianCount(c) == 0) return "noguardians";
        if (!hasSms(c)) return "nosms";
        if (!hasNotifications(c)) return "nonotif";
        return null;
    }

    static void log(Context c, String text) {
        synchronized (PhysicalShield.class) {
            try {
                SharedPreferences p = sp(c);
                JSONArray old = new JSONArray(p.getString("log", "[]"));
                JSONArray out = new JSONArray();
                JSONObject o = new JSONObject();
                o.put("t", System.currentTimeMillis());
                o.put("x", text);
                out.put(o);
                for (int i = 0; i < old.length() && i < 39; i++) out.put(old.get(i));
                p.edit().putString("log", out.toString()).apply();
            } catch (Exception ignored) {
                // Logging must never break an alert.
            }
        }
    }

    static boolean needsService(Context c) {
        SharedPreferences p = sp(c);
        return p.getBoolean("sos_on", false) || p.getBoolean("incident_on", false);
    }

    /* ------------------------------------------------------------------ */
    /* Turning the shortcut on and off                                     */
    /* ------------------------------------------------------------------ */

    /** Returns "ok" or a code: noguardians, nosms, nonotif. */
    static String setSos(Context c, boolean on) {
        if (on) {
            String err = readiness(c);
            if (err != null) return err;
            sp(c).edit().putBoolean("sos_on", true).apply();
            log(c, "Power button SOS turned on (" + presses(c) + " presses).");
        } else {
            sp(c).edit().putBoolean("sos_on", false).remove("practice_until").apply();
            log(c, "Power button SOS turned off.");
        }
        PhysicalShieldService.ensure(c);
        return "ok";
    }

    /* ------------------------------------------------------------------ */
    /* The SOS itself                                                      */
    /* ------------------------------------------------------------------ */

    /** Called by the service when the power button was pressed the chosen number of times. */
    static void onSos(Context c) {
        SharedPreferences p = sp(c);
        long now = System.currentTimeMillis();

        if (now < p.getLong("practice_until", 0)) {
            p.edit().putLong("practice_hit", now).remove("practice_until").apply();
            log(c, "Practice: " + presses(c) + " presses were detected. Nothing was sent.");
            buzz(c);
            return;
        }
        if (now - p.getLong("last_sos", 0) < SOS_COOLDOWN_MS) return;

        if (guardianCount(c) == 0 || !hasSms(c)) {
            log(c, "SOS pressed but could not be sent. Add a guardian number and allow SMS.");
            showProblem(c);
            buzz(c);
            return;
        }
        p.edit().putLong("last_sos", now).apply();
        fire(c, "sos");
    }

    /** Sends the alert. The first SMS goes out immediately, before anything that could be slow. */
    static void fire(Context c, String reason) {
        boolean test = "test".equals(reason);
        long now = System.currentTimeMillis();
        Location loc = lastKnown(c);
        int n = sendSms(c, buildSms(c, reason, loc));
        if (n > 0) LocationPrompt.onSosLocationOff(c, !test);

        if (test) {
            log(c, n > 0 ? "Test alert sent to " + n + " guardian(s)." : "Test alert could not be sent.");
            return;
        }

        sp(c).edit().putBoolean("incident_on", true).putLong("incident_at", now)
                .putString("incident_reason", reason).apply();
        if (n > 0) log(c, "ALERT sent to " + n + " guardian(s): SOS power button.");
        else log(c, "ALERT could not be sent. Add a guardian number and allow SMS.");

        buzz(c);
        showIncident(c, n);

        if (n > 0) {
            if (hasLocation(c)) LiveLocationService.start(c);
            VoiceEmergency.followUp(c, loc);
        }
        if (alarmEnabled(c)) PhysicalShieldService.send(c, PhysicalShieldService.ACT_START_ALARM, null);
        PhysicalShieldService.ensure(c);
    }

    /** "I'm safe": stops the alarm and the live location, and tells guardians if an alert had gone out. */
    static synchronized void markSafe(Context c) {
        SharedPreferences p = sp(c);
        boolean incident = p.getBoolean("incident_on", false);
        p.edit().remove("incident_on").apply();
        cancelNotif(c, N_INCIDENT);
        cancelNotif(c, N_PROBLEM);
        PhysicalShieldService.command(c, PhysicalShieldService.ACT_STOP_ALL);
        LiveLocationService.stop(c, true);
        LocationPrompt.stopWatch();

        if (incident) {
            int n = sendSms(c, GuardianAlert.owner(c)
                    + " says they are safe now. Sorry for the worry. - CyberShield");
            log(c, "Marked safe. Guardians told (" + n + ").");
        }
        PhysicalShieldService.ensure(c);
    }

    /** After the phone restarts or the app updates: start the shortcut again. */
    static void restore(Context c) {
        try {
            if (needsService(c)) PhysicalShieldService.ensure(c);
        } catch (Exception e) {
            log(c, "Could not restore Physical Shield after restart: " + e.getClass().getSimpleName());
        }
    }

    /** Called whenever the app is on screen: the best moment for Android to give the service its location access. */
    static void resumeFromApp(Context c) {
        try {
            if (sosOn(c)) PhysicalShieldService.ensure(c);
        } catch (Exception ignored) {
            // Nothing else to do.
        }
    }

    /** An alert that was never marked safe stops counting as "active" after two hours. */
    static void expireOldIncident(Context c) {
        SharedPreferences p = sp(c);
        if (p.getBoolean("incident_on", false)
                && System.currentTimeMillis() > p.getLong("incident_at", 0) + INCIDENT_EXPIRE_MS) {
            p.edit().remove("incident_on").apply();
            cancelNotif(c, N_INCIDENT);
        }
    }

    /* ------------------------------------------------------------------ */
    /* SMS text and sending                                                */
    /* ------------------------------------------------------------------ */

    static String buildSms(Context c, String reason, Location loc) {
        String who = GuardianAlert.owner(c);
        boolean test = "test".equals(reason);
        StringBuilder s = new StringBuilder();
        if (test) {
            s.append("CyberShield TEST (not a real emergency): ").append(who)
                    .append(" is testing the SOS shortcut. ");
        } else {
            s.append("CyberShield EMERGENCY: ").append(who)
                    .append(" may be in danger - they pressed the SOS shortcut (power button). ");
        }
        s.append("Time: ").append(VoiceEmergency.timeNow())
                .append(". Battery: ").append(VoiceEmergency.battery(c)).append(". ");
        s.append(locText(loc)).append(' ');
        if (test) {
            s.append("No action needed.");
        } else {
            s.append("Call ").append(who).append(" now. If there is no answer, call 112.");
            if (hasLocation(c)) s.append(" Live location updates will follow for 30 minutes.");
        }
        return s.toString();
    }

    static String locText(Location loc) {
        if (loc == null) return "Location is not available right now.";
        long ageMin = Math.max(0, (System.currentTimeMillis() - loc.getTime()) / 60000L);
        List<String> bits = new ArrayList<>();
        if (loc.hasAccuracy()) bits.add("about " + Math.round(loc.getAccuracy()) + " m");
        if (ageMin >= 2) bits.add(ageMin + " min old");
        String url = String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f",
                loc.getLatitude(), loc.getLongitude());
        String extra = bits.isEmpty() ? "" : " (" + join(bits) + ")";
        return "Location: " + url + extra + ".";
    }

    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) b.append(", ");
            b.append(l.get(i));
        }
        return b.toString();
    }

    /** Sends to every saved guardian. Returns how many messages were accepted by the phone. */
    @SuppressWarnings("deprecation")
    static int sendSms(Context c, String text) {
        List<String> guardians = GuardianAlert.list(c, "guardians");
        if (guardians.isEmpty() || !hasSms(c)) return 0;
        int sent = 0;
        try {
            SmsManager m = Build.VERSION.SDK_INT >= 31
                    ? c.getSystemService(SmsManager.class) : SmsManager.getDefault();
            for (String g : guardians) {
                try {
                    String to = GuardianAlert.dest(c, g);
                    if (to.isEmpty()) continue;
                    java.util.ArrayList<String> parts = m.divideMessage(text);
                    m.sendMultipartTextMessage(to, null, parts, GuardianAlert.sentIntents(c, parts.size()), null);
                    sent++;
                } catch (Exception e) {
                    log(c, "SMS to one guardian failed: " + e.getClass().getSimpleName());
                }
            }
        } catch (Exception e) {
            log(c, "SMS could not start: " + e.getClass().getSimpleName());
        }
        return sent;
    }

    /* ------------------------------------------------------------------ */
    /* Location                                                            */
    /* ------------------------------------------------------------------ */

    /** Newest location the phone already knows. No waiting. Null if none or older than 6 hours. */
    static Location lastKnown(Context c) {
        if (!hasLocation(c)) return null;
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = null;
            for (String pr : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(pr);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Exception ignored) {
                    // This provider is not available. Try the next one.
                }
            }
            if (best != null && System.currentTimeMillis() - best.getTime() > 6L * 3600000L) return null;
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /* ------------------------------------------------------------------ */
    /* Vibration                                                           */
    /* ------------------------------------------------------------------ */

    /** Three short buzzes: the person feels that the SOS was accepted without looking at the phone. */
    @SuppressWarnings("deprecation")
    static void buzz(Context c) {
        try {
            Vibrator v;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager vm = (VibratorManager) c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                v = vm == null ? null : vm.getDefaultVibrator();
            } else {
                v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (v == null || !v.hasVibrator()) return;
            VibrationEffect fx = VibrationEffect.createWaveform(new long[]{0, 250, 120, 250, 120, 250}, -1);
            v.vibrate(fx, new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
        } catch (Exception ignored) {
            // No buzz is better than a crash.
        }
    }

    /* ------------------------------------------------------------------ */
    /* Notifications                                                       */
    /* ------------------------------------------------------------------ */

    static void ensureChannels(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel alert = new NotificationChannel(CH_ALERT, "Physical Shield alerts",
                    NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("SOS alert status and the I'm safe button");
            alert.enableVibration(true);
            alert.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(alert);

            NotificationChannel watch = new NotificationChannel(CH_WATCH, "Physical Shield running",
                    NotificationManager.IMPORTANCE_LOW);
            watch.setDescription("Shows while the power button SOS is on");
            nm.createNotificationChannel(watch);

            NotificationChannel info = new NotificationChannel(CH_INFO, "Physical Shield reminders",
                    NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(info);
        } catch (Exception ignored) {
            // Nothing else to do.
        }
    }

    static Intent openAppIntent(Context c) {
        return new Intent(c, MainActivity.class)
                .putExtra("open_physical", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    static PendingIntent openAppPi(Context c) {
        return PendingIntent.getActivity(c, RC_OPEN, openAppIntent(c),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent safePi(Context c) {
        return PendingIntent.getBroadcast(c, RC_SAFE,
                new Intent(c, PhysicalShieldReceiver.class).setAction(ACT_SAFE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent stopAlarmPi(Context c) {
        return PendingIntent.getBroadcast(c, RC_STOP,
                new Intent(c, PhysicalShieldReceiver.class).setAction(ACT_STOP_ALARM),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void cancelNotif(Context c, int id) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(id);
        } catch (Exception ignored) {
            // Nothing else to do.
        }
    }

    @SuppressWarnings("deprecation")
    static void showIncident(Context c, int sentTo) {
        try {
            ensureChannels(c);
            String text = sentTo > 0
                    ? "Your guardians were told and get location updates. If this was a mistake, tap I'm safe."
                    : "Guardians could NOT be messaged. Add a guardian number and allow SMS.";
            Notification.Builder b = new Notification.Builder(c, CH_ALERT)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("SOS alert sent")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentIntent(openAppPi(c))
                    .addAction(0, "I'm safe", safePi(c));
            if (alarmEnabled(c)) b.addAction(0, "Stop alarm", stopAlarmPi(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(N_INCIDENT, b.build());
        } catch (Exception ignored) {
            // Nothing else to do.
        }
    }

    /** The SOS was pressed but there was nobody to send it to. */
    @SuppressWarnings("deprecation")
    static void showProblem(Context c) {
        try {
            ensureChannels(c);
            String text = "Add a guardian number in Guardian Alert and allow SMS, so the SOS can reach someone.";
            Notification.Builder b = new Notification.Builder(c, CH_ALERT)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("SOS could not be sent")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentIntent(openAppPi(c));
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(N_PROBLEM, b.build());
        } catch (Exception ignored) {
            // Nothing else to do.
        }
    }

    /* ------------------------------------------------------------------ */
    /* State for the page                                                  */
    /* ------------------------------------------------------------------ */

    static String stateJson(Context c) {
        try {
            SharedPreferences p = sp(c);
            long now = System.currentTimeMillis();
            JSONObject o = new JSONObject();
            o.put("now", now);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("guardians", guardianCount(c));
            o.put("owner", GuardianAlert.sp(c).getString("owner", ""));

            JSONObject pm = new JSONObject();
            pm.put("sms", hasSms(c));
            pm.put("location", hasLocation(c));
            pm.put("bgloc", hasBgLocation(c));
            pm.put("notif", hasNotifications(c));
            pm.put("battery", batteryFree(c));
            o.put("perms", pm);

            JSONObject s = new JSONObject();
            s.put("on", sosOn(c));
            s.put("presses", presses(c));
            s.put("running", PhysicalShieldService.running);
            s.put("practiceUntil", p.getLong("practice_until", 0));
            s.put("practiceHit", p.getLong("practice_hit", 0));
            s.put("lastPress", p.getLong("last_press", 0));
            s.put("pressCount", p.getInt("press_count", 0));
            o.put("sos", s);

            JSONObject st = new JSONObject();
            st.put("alarm", alarmEnabled(c));
            o.put("settings", st);

            JSONObject inc = new JSONObject();
            inc.put("on", p.getBoolean("incident_on", false));
            inc.put("at", p.getLong("incident_at", 0));
            inc.put("alarm", PhysicalShieldService.alarmOn);
            inc.put("live", LiveLocationService.isRunning());
            o.put("incident", inc);

            o.put("log", new JSONArray(p.getString("log", "[]")));
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }
}
