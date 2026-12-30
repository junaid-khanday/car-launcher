package com.carlauncher;

/** Plain-language explanations for common OBD-II fault codes (read-only, informational). */
final class Faults {
    static final class Info {
        final String name, cause, advice;
        Info(String name, String cause, String advice) {
            this.name = name; this.cause = cause; this.advice = advice;
        }
    }

    private static final String[][] TABLE = {
        {"P0101", "Mass air flow sensor range/performance", "Dirty MAF, air leak or clogged filter", "Usually drivable; clean filter, check intake"},
        {"P0102", "Mass air flow circuit low input", "Unplug or faulty MAF sensor", "Drivable with reduced power; check connection"},
        {"P0103", "Mass air flow circuit high input", "Wiring short or faulty MAF", "Check wiring before longer trips"},
        {"P0112", "Intake air temperature low input", "IAT sensor or wiring", "Usually drivable"},
        {"P0113", "Intake air temperature high input", "IAT sensor unplugged or shorted", "Usually drivable"},
        {"P0115", "Engine coolant temperature circuit", "ECT sensor or wiring", "Watch temperature gauge"},
        {"P0117", "Engine coolant temperature low input", "ECT sensor short", "Watch temperature gauge"},
        {"P0118", "Engine coolant temperature high input", "ECT sensor open circuit", "Watch temperature gauge"},
        {"P0121", "Throttle position sensor performance", "Dirty or worn TPS", "Drivable; service soon"},
        {"P0122", "Throttle position sensor low input", "TPS wiring or connection", "Reduced power; check connection"},
        {"P0123", "Throttle position sensor high input", "TPS shorted or connector", "Reduced power; check connection"},
        {"P0128", "Coolant thermostat below regulating temp", "Stuck-open thermostat", "Drivable; replace thermostat to protect engine"},
        {"P0130", "O2 sensor circuit (bank 1, sensor 1)", "Ageing sensor or exhaust leak", "Drivable; lower fuel economy"},
        {"P0131", "O2 sensor low voltage (bank 1, sensor 1)", "Exhaust leak or sensor", "Drivable; check exhaust"},
        {"P0132", "O2 sensor high voltage (bank 1, sensor 1)", "Sensor short or contamination", "Drivable; service soon"},
        {"P0133", "O2 sensor slow response (bank 1, sensor 1)", "Ageing or sooted sensor", "Drivable; economy affected"},
        {"P0135", "O2 sensor heater (bank 1, sensor 1)", "Heater circuit or fuse", "Drivable; emissions/cold start affected"},
        {"P0141", "O2 sensor heater (bank 1, sensor 2)", "Heater circuit or fuse", "Drivable; emissions affected"},
        {"P0171", "System too lean (bank 1)", "Vacuum/intake leak, low fuel pressure, dirty MAF", "Drivable but avoid hard acceleration; check for leaks"},
        {"P0172", "System too rich (bank 1)", "Stuck injector, leaking pressure regulator, dirty air filter", "Drivable; service soon to protect catalytic converter"},
        {"P0201", "Injector circuit open / cylinder 1", "Injector or wiring", "Misfire; avoid heavy load, service soon"},
        {"P0202", "Injector circuit open / cylinder 2", "Injector or wiring", "Misfire; avoid heavy load, service soon"},
        {"P0203", "Injector circuit open / cylinder 3", "Injector or wiring", "Misfire; avoid heavy load, service soon"},
        {"P0204", "Injector circuit open / cylinder 4", "Injector or wiring", "Misfire; avoid heavy load, service soon"},
        {"P0300", "Random / multiple cylinder misfire", "Ignition, fuel or compression issue", "If flashing check-engine light, stop and tow"},
        {"P0301", "Cylinder 1 misfire detected", "Plug, coil, injector or compression", "If light flashes, stop; otherwise service soon"},
        {"P0302", "Cylinder 2 misfire detected", "Plug, coil, injector or compression", "If light flashes, stop; otherwise service soon"},
        {"P0303", "Cylinder 3 misfire detected", "Plug, coil, injector or compression", "If light flashes, stop; otherwise service soon"},
        {"P0304", "Cylinder 4 misfire detected", "Plug, coil, injector or compression", "If light flashes, stop; otherwise service soon"},
        {"P0325", "Knock sensor circuit (bank 1)", "Sensor or wiring", "Avoid high load; check sensor"},
        {"P0335", "Crankshaft position sensor circuit", "Sensor, gap or wiring", "May stall unexpectedly; service promptly"},
        {"P0340", "Camshaft position sensor circuit", "Sensor or wiring", "May stall or hard start; service promptly"},
        {"P0401", "Exhaust gas recirculation flow insufficient", "Clogged EGR passages or valve", "Usually drivable; emissions service"},
        {"P0420", "Catalyst system efficiency below threshold (bank 1)", "Ageing catalytic converter or exhaust leak", "Drivable; have exhaust checked"},
        {"P0442", "Evaporative emission leak detected (small)", "Loose or cracked fuel cap / hose", "Tighten fuel cap; usually drivable"},
        {"P0455", "Evaporative emission leak detected (large)", "Missing fuel cap or open hose", "Tighten cap / inspect hoses"},
        {"P0463", "Fuel level sensor circuit high input", "Fuel sender or wiring", "Gauge unreliable; fill up conservatively"},
        {"P0500", "Vehicle speed sensor malfunction", "VSS sensor or wiring", "Speedometer / cruise affected; service soon"},
        {"P0505", "Idle control system malfunction", "Dirty throttle body or IAC valve", "Drivable; may stall at idle"},
        {"P0562", "System voltage low", "Battery or charging system", "Check alternator and battery soon"},
        {"P0563", "System voltage high", "Alternator regulator", "Check charging system; avoid long drives"},
        {"P0606", "ECM / PCM processor fault", "Control module internal fault", "Have diagnostics checked; may affect driveability"},
        {"P0700", "Transmission control system fault", "Generic transmission fault; read TCM codes", "Check transmission soon"},
        {"P0850", "Park / neutral switch input circuit", "Gear position switch or wiring", "May affect starting or shift indication"},
        {"P1111", "Coolant thermostat (manufacturer-specific)", "Thermostat sticking open", "Watch engine temperature"},
        {"U0100", "Lost communication with ECM / PCM", "Wiring, battery or module fault", "Check battery/connections; stop if power loss"}
    };

    private Faults() {}

    static Info explain(String code) {
        if (code == null || code.isEmpty()) return null;
        for (String[] row : TABLE) if (row[0].equals(code)) return new Info(row[1], row[2], row[3]);
        return generic(code);
    }

    private static Info generic(String code) {
        char sys = code.charAt(0);
        String area = sys == 'P' ? "powertrain" : sys == 'C' ? "chassis" : sys == 'B' ? "body" : "network";
        String first = code.length() > 1 ? code.substring(0, 2) : code;
        String group;
        switch (first) {
            case "P0": group = "fuel/air or ignition system"; break;
            case "P1": group = "manufacturer-specific engine/transmission"; break;
            case "P2": group = "fuel/air or ignition system"; break;
            case "P3": group = "manufacturer-specific"; break;
            case "C0": group = "brakes, steering or suspension"; break;
            case "B0": group = "body electronics"; break;
            case "U0": group = "vehicle network communication"; break;
            default: group = area; break;
        }
        return new Info("Code " + code + " (" + area + ")",
                "Related to the " + group + "; exact cause needs a full scan tool",
                "Note the code and have it checked; do not clear or ignore a flashing check-engine light");
    }
}
