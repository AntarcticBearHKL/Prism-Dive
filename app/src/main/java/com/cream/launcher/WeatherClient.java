package com.cream.launcher;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.CancellationSignal;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** A tiny no-key weather reading from the device's own location, then Open-Meteo. */
public final class WeatherClient {

    private static final String TAG = "CreamWeather";
    private static final long LOCATION_FRESH_MS = 15L * 60L * 1000L;
    private static final long PROVIDER_TIMEOUT_MS = 6_000L;

    public static final class Hour {
        public final String time;
        public final String temperature;
        public final String condition;
        public final int code;

        public Hour(String time, String temperature, String condition, int code) {
            this.time = time;
            this.temperature = temperature;
            this.condition = condition;
            this.code = code;
        }
    }

    public static final class Day {
        public final String date;
        public final String temperature;
        public final String condition;
        public final int code;

        public Day(String date, String temperature, String condition, int code) {
            this.date = date;
            this.temperature = temperature;
            this.condition = condition;
            this.code = code;
        }
    }

    public static final class Weather {
        public final String temperature;
        public final String condition;
        public final String location;
        public final int code;
        public final long fetchedAt;
        public final List<Hour> hours;
        public final List<Day> days;

        Weather(String temperature, String condition, String location, int code,
                long fetchedAt, List<Hour> hours, List<Day> days) {
            this.temperature = temperature;
            this.condition = condition;
            this.location = location == null ? "" : location;
            this.code = code;
            this.fetchedAt = fetchedAt;
            this.hours = hours;
            this.days = days;
        }
    }

    private WeatherClient() {
    }

    @Nullable
    public static Weather fetch(Context context) {
        Location location = deviceLocation(context);
        if (location == null) {
            Log.i(TAG, "no device location available");
            return null;
        }
        String name = locationName(context, location);
        Log.i(TAG, "device location " + location.getLatitude() + ","
                + location.getLongitude() + " (" + name + ")");
        return fetchForCoordinates(location.getLatitude(), location.getLongitude(), name);
    }

    @Nullable
    private static Location deviceLocation(Context context) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        LocationManager manager = (LocationManager) context.getSystemService(
                Context.LOCATION_SERVICE);
        if (manager == null) return null;

        Location best = lastKnown(manager);
        if (best != null
                && System.currentTimeMillis() - best.getTime() <= LOCATION_FRESH_MS) {
            return best;
        }

        for (String provider : new String[]{
                LocationManager.FUSED_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER}) {
            Location current = currentLocation(manager, provider);
            if (current != null && (best == null || current.getTime() >= best.getTime())) {
                best = current;
            }
            if (best != null
                    && System.currentTimeMillis() - best.getTime() <= LOCATION_FRESH_MS) {
                return best;
            }
        }
        // A stale last-known fix is still the device's location, unlike an IP guess.
        return best;
    }

    @Nullable
    private static Location lastKnown(LocationManager manager) {
        Location best = null;
        for (String provider : new String[]{
                LocationManager.FUSED_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.GPS_PROVIDER,
                LocationManager.PASSIVE_PROVIDER}) {
            try {
                Location candidate = manager.getLastKnownLocation(provider);
                if (candidate != null && (best == null || candidate.getTime() > best.getTime())) {
                    best = candidate;
                }
            } catch (Exception ignored) {
                // The provider may be absent or not permitted for this app.
            }
        }
        return best;
    }

    @Nullable
    private static Location currentLocation(LocationManager manager, String provider) {
        try {
            if (!manager.isProviderEnabled(provider)) return null;
        } catch (Exception ignored) {
            return null;
        }
        CancellationSignal cancel = new CancellationSignal();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Location> result = new AtomicReference<>();
        try {
            manager.getCurrentLocation(provider, cancel, Runnable::run, location -> {
                if (location != null) result.set(location);
                latch.countDown();
            });
            latch.await(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Try the next provider.
        } finally {
            cancel.cancel();
        }
        return result.get();
    }

    private static String locationName(Context context, Location location) {
        if (!Geocoder.isPresent()) return "";
        try {
            Geocoder geocoder = new Geocoder(context, Locale.getDefault());
            List<Address> addresses = geocoder.getFromLocation(
                    location.getLatitude(), location.getLongitude(), 1);
            if (addresses != null && !addresses.isEmpty()) {
                Address address = addresses.get(0);
                return label(address.getLocality(), address.getSubAdminArea(),
                        address.getAdminArea(), address.getCountryName());
            }
        } catch (Exception ignored) {
            // A network geocoder can fail; the coordinates still drive the weather.
        }
        return "";
    }

    @Nullable
    private static Weather fetchForCoordinates(double latitude, double longitude, String name) {
        String url = "https://api.open-meteo.com/v1/forecast"
                + "?latitude=" + String.format(Locale.US, "%.4f", latitude)
                + "&longitude=" + String.format(Locale.US, "%.4f", longitude)
                + "&current=temperature_2m,weather_code"
                + "&hourly=temperature_2m,weather_code"
                + "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                + "&past_days=14&forecast_days=16&timezone=auto";
        JSONObject root = getJson(url);
        JSONObject current = root == null ? null : root.optJSONObject("current");
        if (current == null) return null;
        double temperature = current.optDouble("temperature_2m", Double.NaN);
        if (Double.isNaN(temperature)) return null;
        int code = current.optInt("weather_code", -1);
        return new Weather(
                Math.round(temperature) + "°C",
                conditionFor(code),
                name,
                code,
                System.currentTimeMillis(),
                parseHours(root, current.optString("time", "")),
                parseDays(root));
    }

    private static List<Day> parseDays(JSONObject root) {
        List<Day> days = new ArrayList<>();
        JSONObject daily = root.optJSONObject("daily");
        if (daily == null) return days;
        JSONArray times = daily.optJSONArray("time");
        JSONArray highs = daily.optJSONArray("temperature_2m_max");
        JSONArray codes = daily.optJSONArray("weather_code");
        if (times == null || highs == null || codes == null) return days;
        for (int i = 0; i < times.length(); i++) {
            String date = times.optString(i, "");
            if (date.length() < 10) continue;
            double high = highs.optDouble(i, Double.NaN);
            if (Double.isNaN(high)) continue;
            int code = codes.optInt(i, -1);
            days.add(new Day(date.substring(0, 10), Math.round(high) + "°C",
                    conditionFor(code), code));
        }
        return days;
    }

    private static String label(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.trim().isEmpty()) {
                return candidate.trim();
            }
        }
        return "";
    }

    private static List<Hour> parseHours(JSONObject root, String currentIso) {
        List<Hour> hours = new ArrayList<>();
        JSONObject hourly = root.optJSONObject("hourly");
        if (hourly == null) return hours;
        JSONArray times = hourly.optJSONArray("time");
        JSONArray temperatures = hourly.optJSONArray("temperature_2m");
        JSONArray codes = hourly.optJSONArray("weather_code");
        if (times == null || temperatures == null || codes == null) return hours;

        int start = 0;
        if (!currentIso.isEmpty()) {
            for (int i = 0; i < times.length(); i++) {
                if (times.optString(i, "").compareTo(currentIso) > 0) {
                    start = i;
                    break;
                }
            }
        }

        int end = Math.min(times.length(), start + 24);
        for (int i = start; i < end; i++) {
            double temperature = temperatures.optDouble(i, Double.NaN);
            if (Double.isNaN(temperature)) continue;
            String iso = times.optString(i, "");
            String label = iso.length() >= 16 ? iso.substring(11, 16) : iso;
            int code = codes.optInt(i, -1);
            hours.add(new Hour(label, Math.round(temperature) + "°C",
                    conditionFor(code), code));
        }
        return hours;
    }

    public static int codeForCondition(String condition) {
        if (condition.contains("THUNDER")) return 95;
        if (condition.contains("SNOW") || condition.contains("SLEET")) return 71;
        if (condition.contains("FREEZING")) return 66;
        if (condition.contains("RAIN") || condition.contains("SHOWER")) return 61;
        if (condition.contains("DRIZZLE")) return 51;
        if (condition.contains("FOG") || condition.contains("MIST")) return 45;
        if (condition.contains("OVERCAST")) return 3;
        if (condition.contains("CLOUD")) return 2;
        if (condition.contains("CLEAR") || condition.contains("SUNNY")) return 0;
        return -1;
    }

    @Nullable
    private static JSONObject getJson(String url) {
        String body = request(url);
        if (body == null) return null;
        try {
            return new JSONObject(body);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    private static String request(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("Accept", "application/json, text/plain, */*");
            connection.setRequestProperty("User-Agent", "PrismDive/1.0");

            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) return null;

            try (InputStream stream = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line).append('\n');
                }
                return body.toString().trim();
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String conditionFor(int code) {
        switch (code) {
            case 0:
                return "CLEAR";
            case 1:
                return "MAINLY CLEAR";
            case 2:
                return "PARTLY CLOUDY";
            case 3:
                return "OVERCAST";
            case 45:
            case 48:
                return "FOG";
            case 51:
            case 53:
            case 55:
                return "DRIZZLE";
            case 56:
            case 57:
                return "FREEZING DRIZZLE";
            case 61:
            case 63:
            case 65:
                return "RAIN";
            case 66:
            case 67:
                return "FREEZING RAIN";
            case 71:
            case 73:
            case 75:
                return "SNOW";
            case 77:
                return "SNOW GRAINS";
            case 80:
            case 81:
            case 82:
                return "RAIN SHOWERS";
            case 85:
            case 86:
                return "SNOW SHOWERS";
            case 95:
            case 96:
            case 99:
                return "THUNDERSTORM";
            default:
                return "WEATHER";
        }
    }
}
