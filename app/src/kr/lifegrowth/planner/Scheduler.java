package kr.lifegrowth.planner;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

final class Scheduler {
    static final String ACTION = "kr.lifegrowth.planner.ALARM";

    static PendingIntent pending(Context c, int id) {
        Intent i = new Intent(c, AlarmReceiver.class);
        i.setAction(ACTION);
        i.putExtra("id", id);
        return PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static long next(int hour, int minute) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis() + 30000L) cal.add(Calendar.DAY_OF_YEAR, 1);
        return cal.getTimeInMillis();
    }

    static void scheduleAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        SharedPreferences p = c.getSharedPreferences("lg", 0);
        for (int id = 1; id <= 4; id++) am.cancel(pending(c, id));
        try {
            JSONArray a = new JSONArray(p.getString("alarms", "[]"));
            for (int k = 0; k < a.length(); k++) {
                JSONObject o = a.getJSONObject(k);
                if (!o.optBoolean("on", true)) continue;
                int id = o.getInt("id");
                if (id < 1 || id > 4) continue;
                long t = next(o.getInt("h"), o.getInt("m"));
                PendingIntent pi = pending(c, id);
                boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
                try {
                    if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                } catch (SecurityException e) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                }
            }
        } catch (Exception e) {
            // a broken setting must never crash the app or the receiver
        }
    }

    /** Day number (1-based) counted from the stored start date, or 0 when it is not set or out of range. */
    static int dayNumber(Context c) {
        SharedPreferences p = c.getSharedPreferences("lg", 0);
        String s = p.getString("start", "");
        int total = p.getInt("total", 105);
        try {
            String[] x = s.split("-");
            Calendar st = Calendar.getInstance();
            st.set(Integer.parseInt(x[0]), Integer.parseInt(x[1]) - 1, Integer.parseInt(x[2]), 0, 0, 0);
            st.set(Calendar.MILLISECOND, 0);
            Calendar now = Calendar.getInstance();
            now.set(Calendar.HOUR_OF_DAY, 0);
            now.set(Calendar.MINUTE, 0);
            now.set(Calendar.SECOND, 0);
            now.set(Calendar.MILLISECOND, 0);
            long diff = Math.round((now.getTimeInMillis() - st.getTimeInMillis()) / 86400000.0);
            int n = (int) diff + 1;
            return (n >= 1 && n <= total) ? n : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
