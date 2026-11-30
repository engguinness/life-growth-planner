package kr.lifegrowth.planner;

import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The phone's calendars, a Google account's included, read through the calendar provider.
 * Nothing here uses the internet: the app sees what the phone has already synced.
 * Reading needs READ_CALENDAR. Adding an event opens the calendar app's own "new event" screen,
 * where the user saves it; that needs no permission and the app never writes to a calendar itself.
 */
final class Cal {
    static final String PERM = "android.permission.READ_CALENDAR";
    private static final String GOOGLE_CALENDAR = "com.google.android.calendar";
    private static final int MAX_ROWS = 500;

    private static final String[] RICH = {
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS
    };
    private static final String[] PLAIN = {
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_ID
    };

    private Cal() {
    }

    static boolean granted(Context ctx) {
        return ctx.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Every event instance that touches [from, to), recurring events expanded, earliest first, as a JSON array of
     * {id, b, e, t, a, cal, loc, col, x}: begin and end in epoch milliseconds, a = 1 for an all-day event
     * (its b and e are then UTC midnights), x = 1 for an event that is cancelled or that the user declined.
     * Only calendars that are switched on in the calendar app are included.
     */
    static String events(Context ctx, long from, long to) {
        JSONArray out = new JSONArray();
        if (!granted(ctx)) return out.toString();
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, from);
        ContentUris.appendId(b, to);
        Uri uri = b.build();
        String order = CalendarContract.Instances.BEGIN + " ASC";
        Cursor c = null;
        try {
            boolean rich = true;
            try {
                c = ctx.getContentResolver().query(uri, RICH, CalendarContract.Instances.VISIBLE + "=1", null, order);
            } catch (Exception e) {
                rich = false;                                   // a calendar provider that lacks one of the newer columns
                c = ctx.getContentResolver().query(uri, PLAIN, null, null, order);
            }
            int n = 0;
            while (c != null && c.moveToNext() && n++ < MAX_ROWS) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("b", c.getLong(1));
                o.put("e", c.getLong(2));
                o.put("t", c.isNull(3) ? "" : c.getString(3));
                o.put("a", c.getInt(4) != 0 ? 1 : 0);
                o.put("cal", c.getLong(5));
                if (rich) {
                    o.put("loc", c.isNull(6) ? "" : c.getString(6));
                    o.put("col", c.isNull(7) ? 0 : c.getInt(7));
                    boolean cancelled = !c.isNull(8) && c.getInt(8) == CalendarContract.Events.STATUS_CANCELED;
                    boolean declined = !c.isNull(9) && c.getInt(9) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED;
                    o.put("x", cancelled || declined ? 1 : 0);
                }
                out.put(o);
            }
        } catch (Exception e) {
            // no calendar provider on this device, or it refused: the page shows a day without events
        } finally {
            if (c != null) c.close();
        }
        return out.toString();
    }

    /** The calendars on the phone as a JSON array of {id, name, acc, google, col, vis}. */
    static String calendars(Context ctx) {
        JSONArray out = new JSONArray();
        if (!granted(ctx)) return out.toString();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(CalendarContract.Calendars.CONTENT_URI, new String[] {
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.ACCOUNT_TYPE,
                    CalendarContract.Calendars.CALENDAR_COLOR,
                    CalendarContract.Calendars.VISIBLE
            }, null, null, CalendarContract.Calendars.ACCOUNT_NAME + " ASC, " + CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC");
            int n = 0;
            while (c != null && c.moveToNext() && n++ < 100) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("name", c.isNull(1) ? "" : c.getString(1));
                o.put("acc", c.isNull(2) ? "" : c.getString(2));
                o.put("google", "com.google".equals(c.isNull(3) ? "" : c.getString(3)) ? 1 : 0);
                o.put("col", c.isNull(4) ? 0 : c.getInt(4));
                o.put("vis", c.getInt(5) != 0 ? 1 : 0);
                out.put(o);
            }
        } catch (Exception e) {
            // same as above: an empty list
        } finally {
            if (c != null) c.close();
        }
        return out.toString();
    }

    /** The calendar app's "new event" screen, filled in. The event exists only once the user saves it there. */
    static Intent insert(String title, long begin, long end, String where) {
        Intent i = new Intent(Intent.ACTION_INSERT);
        i.setData(CalendarContract.Events.CONTENT_URI);
        i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin);
        i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end);
        i.putExtra(CalendarContract.Events.TITLE, title == null ? "" : title);
        if (where != null && where.length() > 0) i.putExtra(CalendarContract.Events.EVENT_LOCATION, where);
        return i;
    }

    /** One event, opened in the calendar app. Begin and end pick the right instance of a repeating event. */
    static Intent view(long eventId, long begin, long end) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId));
        i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin);
        i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end);
        return i;
    }

    /** The calendar app, opened on the day that contains the given moment. */
    static Intent day(long millis) {
        Uri.Builder b = CalendarContract.CONTENT_URI.buildUpon().appendPath("time");
        ContentUris.appendId(b, millis);
        return new Intent(Intent.ACTION_VIEW).setData(b.build());
    }

    /**
     * Opens the intent in Google Calendar when the phone has it, otherwise in whatever calendar app it has.
     * The last attempt names the content type itself, for a phone whose calendar provider does not tell it to the system.
     */
    static boolean start(Context ctx, Intent i) {
        try {
            i.setPackage(GOOGLE_CALENDAR);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            // Google Calendar is not installed or is switched off
        }
        try {
            i.setPackage(null);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            // no app answered the plain form
        }
        try {
            Uri u = i.getData();
            String path = u == null ? "" : String.valueOf(u.getPath());
            String type = path.startsWith("/time") ? "time/epoch" : Intent.ACTION_INSERT.equals(i.getAction()) ? "vnd.android.cursor.dir/event" : "vnd.android.cursor.item/event";
            i.setDataAndType(u, type);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
