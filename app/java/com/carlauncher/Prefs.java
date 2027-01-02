package com.carlauncher;

import android.content.Context;
import android.content.SharedPreferences;

/** All persistent settings and cached data. No external storage, no network calls here. */
final class Prefs {
    static final String NAME = "carlauncher";

    static final String THEME = "theme";              // auto | day | night
    static final String NIGHT_BRIGHTNESS = "night_brightness";
    static final String UNITS = "units";              // kmh | mph
    static final String SPEED_LIMIT = "speed_limit";  // km/h, 0 = off
    static final String CLOCK_24 = "clock_24";
    static final String WEATHER = "weather";
    static final String IMMERSIVE = "immersive";
    static final String TILE = "tile_";               // tile_<n> = "pkg" or "pkg/Activity"
    static final String MCU_ACTION = "mcu_action";
    static final String MCU_KEY_EXTRA = "mcu_key_extra";
    static final String MCU_GEAR_EXTRA = "mcu_gear_extra";
    static final String MCU_RPM_EXTRA = "mcu_rpm_extra";
    static final String MCU_ILL_EXTRA = "mcu_ill_extra";
    static final String WX_LAT = "wx_lat";
    static final String WX_LON = "wx_lon";
    static final String WX_TIME = "wx_time";
    static final String WX_TEXT = "wx_text";
    static final String WX_TEMP = "wx_temp";
    static final String WX_AQI = "wx_aqi";
    static final String WX_PM25 = "wx_pm25";
    static final String WX_PM10 = "wx_pm10";
    static final String WX_ALERT = "wx_alert";
    static final String WX_CODE = "wx_code";
    static final String WX_WIND = "wx_wind";
    static final String WX_AQI_NUM = "wx_aqi_num";
    static final String WX_PLACE = "wx_place";
    static final String PARKING_START = "parking_start";
    static final String DIST_TOTAL_M = "dist_total_m";
    static final String DIST_DAY_PREFIX = "dist_day_";
    static final String TRIP_A_M = "trip_a_m";
    static final String TRIP_B_M = "trip_b_m";
    static final String ODO_OFFSET_M = "odo_offset_m";
    static final String QUICK_SLOT = "quick_slot_"; // optional icon-grid slot override

    // Car home feature settings
    static final String CAR_IMAGE = "car_image";        // path to chosen photo inside filesDir
    static final String CAR_MODEL = "car_model";        // preset id e.g. swift
    static final String CAR_COLOR = "car_color", CAR_SHAPE = "car_shape", CAR_ROOF = "car_roof"; // look of the home-screen car
    static final String CAR_PLATE = "car_plate", CAR_PLATE_STYLE = "car_plate_style";
    static final String CAR_NAME = "car_name";          // custom display name
    static final String CAR_MILEAGE = "car_mileage";    // km/l (display/reference)
    static final String CAR_MAX_SPEED = "car_max_speed"; // km/h dial/gear reference
    static final String CAR_TANK_L = "car_tank_l";      // tank capacity liters
    static final String IDLE_FUEL = "idle_fuel";        // count fuel while standing with the engine on
    static final String ROAD_CAM = "road_cam";          // camera id that reads the road, empty = none picked
    static final String ROAD_CAM_ON = "road_cam_on";    // 360 view section switch, off until the owner has a camera
    static final String ROAD_CAM_REAR = "road_cam_rear", ROAD_CAM_REAR_PLAIN = "road_cam_rear_plain"; // part with the rear view (0 = none); true = not mirrored
    static final String ROAD_CAM_LEFT = "road_cam_left", ROAD_CAM_RIGHT = "road_cam_right", ROAD_CAM_SIDE_TILT = "road_cam_side_tilt", ROAD_CAM_DRAWN = "road_cam_drawn"; // side views, degrees down, true = drawn road in place of the real view
    static final String ROAD_CAM_FIT = "road_cam_fit";  // where the camera sits, learned while driving
    static final String ROAD_CAM_PART = "road_cam_part", ROAD_CAM_TURN = "road_cam_turn", ROAD_CAM_LENS = "road_cam_lens";
    static final String CAR_FUEL_L = "car_fuel_l";      // fuel left liters
    static final String CAR_AVG_MANUAL = "car_avg_manual"; // manual avg km/h override (0=auto)
    static final String CAR_NEXT_REFUEL_KM = "car_next_refuel_km"; // next refuel at odo km (0=unset)
    static final String INTRO = "intro";                // startup animation on/off
    static final String VOICE = "voice";                // 0=off | 1=tts | 2=custom | 3=chime
    static final String VOICE_WAIT = "voice_wait";      // seconds
    static final String VOICE_EVERY = "voice_every";
    static final String VOICE_MSG = "voice_msg";        // custom TTS greeting text
    static final String TRAFFIC_KEY = "traffic_key";    // the user's own TomTom key for live traffic
    static final String NAV_VOICE = "nav_voice";        // spoken turn directions
    static final String GEAR_VOICE = "gear_voice";      // gear shift voice announcements
    static final String OPEN_AT_START = "open_at_start";
    static final String OBD_PLUG = "obd_plug";          // "wifi:<ip>" or "bt:<mac>"
    static final String OBD_NAME = "obd_name";
    static final String OBD_CC = "obd_cc";              // engine displacement for fuel estimate
    static final String MUTE = "muted";
    static final String MEDIA_ART = "media_art";        // show thumbnail / album art on media card
    static final String MAPS_APP = "maps_app";
    static final String HOME_GEO = "home_geo";
    static final String WORK_GEO = "work_geo";
    static final String REGION = "region_name";
    static final String AUTO_APP = "auto_app";          // "" | "openheadunit" | "other:<id>"
    static final String BUTTON = "button_";             // button_<0..3> = pkg/Activity
    static final String HIDDEN = "hidden_apps";
    static final String FUEL = "fuel_enabled";
    static final String DRIVE_SERVICE = "drive_service";
    static final String GPS_CLOCK = "gps_clock";
    static final String FLOAT_BACK = "float_back";
    static final String UPDATE_URL = "update_url";
    static final String UPDATE_TOKEN = "update_token";
    static final String SETUP_DONE = "setup_done";
    static final String SETUP_SEEN = "setup_seen";
    static final String HOME_PROMPT_SKIP = "home_prompt_skip";
    static final String WX_ENV = "wx_env";
    static final String AUTO_SPEED_LIMIT = "auto_speed_limit";
    static final String SPEED_LIMIT_ON = "speed_limit_on"; // home-screen sign tap: warnings on/off
    static final String ROAD_SPEED_LIMIT = "road_speed_limit";
    static final String ROAD_NAME = "road_name";
    static final String CRASH = "crash";
    static final String CRASH_AT = "crash_at";
    static final String LOW_FUEL_VOICE_AT = "low_fuel_voice_at"; // last low-fuel announcement time

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String str(Context c, String key, String def) { return sp(c).getString(key, def); }
    static void setStr(Context c, String key, String val) { sp(c).edit().putString(key, val).apply(); }
    static boolean bool(Context c, String key, boolean def) { return sp(c).getBoolean(key, def); }
    static void setBool(Context c, String key, boolean val) { sp(c).edit().putBoolean(key, val).apply(); }
    static int integer(Context c, String key, int def) { return sp(c).getInt(key, def); }
    static void setInt(Context c, String key, int val) { sp(c).edit().putInt(key, val).apply(); }
    static long lng(Context c, String key, long def) { return sp(c).getLong(key, def); }
    static void setLng(Context c, String key, long val) { sp(c).edit().putLong(key, val).apply(); }
    static float flt(Context c, String key, float def) { return sp(c).getFloat(key, def); }
    static void setFlt(Context c, String key, float val) { sp(c).edit().putFloat(key, val).apply(); }
    static boolean has(Context c, String key) { return sp(c).contains(key); }

    /** Effective tank capacity in liters (stored value, or the car preset's spec). */
    static float tankCapacity(Context c) {
        float tank = flt(c, CAR_TANK_L, 0f);
        if (tank <= 0f) tank = CarPresets.get(str(c, CAR_MODEL, "swift")).tankL;
        return tank;
    }

    /** Limit used for warnings: 0 when unknown or switched off from the home screen. */
    static int effectiveSpeedLimit(Context c) {
        return bool(c, SPEED_LIMIT_ON, true) ? knownSpeedLimit(c) : 0;
    }

    /** Limit of the current road (or the manual one), regardless of the on/off switch. */
    static int knownSpeedLimit(Context c) {
        if (bool(c, AUTO_SPEED_LIMIT, true)) {
            int road = integer(c, ROAD_SPEED_LIMIT, 0);
            if (road > 0) return road;
        }
        return integer(c, SPEED_LIMIT, 0);
    }

    static String tileOverride(Context c, int slot) { return str(c, TILE + slot, ""); }
    static void tileOverride(Context c, int slot, String value) {
        if (value == null || value.isEmpty()) sp(c).edit().remove(TILE + slot).apply();
        else setStr(c, TILE + slot, value);
    }

    static boolean internetAvailable(Context c) {
        return c.getPackageManager().checkPermission(
                android.Manifest.permission.INTERNET, c.getPackageName())
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    static boolean weatherEnabled(Context c) {
        return internetAvailable(c) && bool(c, WEATHER, true);
    }
}
