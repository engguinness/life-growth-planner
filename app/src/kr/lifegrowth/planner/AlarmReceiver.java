package kr.lifegrowth.planner;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        int id = intent.getIntExtra("id", 0);
        SharedPreferences p = c.getSharedPreferences("lg", 0);
        String title = "LIFE & GROWTH";
        String text = "오늘 장을 펼 시간입니다.";
        try {
            JSONArray a = new JSONArray(p.getString("alarms", "[]"));
            for (int k = 0; k < a.length(); k++) {
                JSONObject o = a.getJSONObject(k);
                if (o.getInt("id") == id) {
                    title = o.optString("title", title);
                    text = o.optString("text", text);
                }
            }
        } catch (Exception e) {
            // keep the defaults
        }
        int n = Scheduler.dayNumber(c);
        if (n > 0) {
            int total = p.getInt("total", 105);
            if (n % 7 == 0) text = "DAY " + n + " / " + total + " · 7일째입니다. 지난 엿새를 닫고 다음 엿새를 엽니다.";
            else text = "DAY " + n + " / " + total + " · " + text;
        }
        Notifier.show(c, id, title, text);
        Scheduler.scheduleAll(c);
    }
}
