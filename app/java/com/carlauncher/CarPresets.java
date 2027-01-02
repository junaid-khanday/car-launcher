package com.carlauncher;

/** Small built-in car presets (spec values based on published manufacturer/market specs). */
final class CarPresets {
    static final class Preset {
        final String id; final String name; final String shape; final int color;
        final float mileageKmpl; final int maxSpeedKmh; final float tankL; // reference/display values
        Preset(String id, String name, String shape, int color, float mileageKmpl, int maxSpeedKmh, float tankL) {
            this.id = id; this.name = name; this.shape = shape; this.color = color;
            this.mileageKmpl = mileageKmpl; this.maxSpeedKmh = maxSpeedKmh; this.tankL = tankL;
        }
    }

    static final Preset[] ALL = new Preset[] {
        // Swift LXI 2026 (petrol manual): ARAI claimed 23-25 km/l; real-world Indian road avg 16.5 km/l, 37L tank (~4.5L reserve), ~165 km/h top speed.
        new Preset("swift", "Swift LXI 2026", "hatch", 0xFFC62828, 16.5f, 165, 37f),
        new Preset("swift_dzire", "Swift Dzire", "sedan", 0xFFBDC3C7, 25.7f, 155, 37f),
        new Preset("baleno", "Baleno", "hatch", 0xFF2C66A6, 22.9f, 180, 37f),
        new Preset("brezza", "Brezza", "suv", 0xFFFFFFFF, 19.8f, 170, 48f),
        new Preset("ertiga", "Ertiga", "van", 0xFF7B8187, 20.5f, 170, 45f),
        new Preset("wagonr", "Wagon R", "hatch", 0xFFD97824, 24.4f, 152, 32f),
        new Preset("fronx", "Fronx", "suv", 0xFF2D3338, 21.5f, 180, 37f),
        new Preset("custom", "Custom", "hatch", 0xFFBDC3C7, 0f, 160, 0f)
    };

    static Preset get(String id) {
        if (id == null) return ALL[0];
        for (Preset p : ALL) if (p.id.equals(id)) return p;
        return ALL[0];
    }

    static String displayName(android.content.Context c) {
        Preset p = get(Prefs.str(c, Prefs.CAR_MODEL, "swift"));
        if ("custom".equals(p.id)) {
            String n = Prefs.str(c, Prefs.CAR_NAME, "").trim();
            if (!n.isEmpty()) return n;
        }
        return p.name;
    }

    /** Body drawn on the home screen: the chosen one, else the one that fits the car model. */
    static String shape(android.content.Context c) {
        String s = Prefs.str(c, Prefs.CAR_SHAPE, "");
        return s.isEmpty() ? get(Prefs.str(c, Prefs.CAR_MODEL, "swift")).shape : s;
    }

    static void apply(android.content.Context c, Preset p) {
        Prefs.setStr(c, Prefs.CAR_MODEL, p.id);
        Prefs.setStr(c, Prefs.CAR_SHAPE, "");
        if (p.mileageKmpl > 0) Prefs.setFlt(c, Prefs.CAR_MILEAGE, p.mileageKmpl);
        if (p.maxSpeedKmh > 0) Prefs.setInt(c, Prefs.CAR_MAX_SPEED, p.maxSpeedKmh);
        if (p.tankL > 0) Prefs.setFlt(c, Prefs.CAR_TANK_L, p.tankL);
        if (!"custom".equals(p.id)) Prefs.setStr(c, Prefs.CAR_NAME, p.name);
    }

    private CarPresets() {}
}