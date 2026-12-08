package com.cream.launcher;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** A tiny no-key weather reading: IP location, then Open-Meteo. */
public final class WeatherClient {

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

    public static final class Weather {
        public final String temperature;
        public final String condition;
        public final String location;
        public final int code;
        public final long fetchedAt;
        public final List<Hour> hours;

        Weather(String temperature, String condition, String location, int code,
                long fetchedAt, List<Hour> hours) {
            this.temperature = temperature;
            this.condition = condition;
            this.location = location == null ? "" : location;
            this.code = code;
            this.fetchedAt = fetchedAt;
            this.hours = hours;
        }
    }

    private static final class Geo {
        final double latitude;
        final double longitude;
        final String name;

        Geo(double latitude, double longitude, String name) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.name = name == null ? "" : name;
        }
    }

    private WeatherClient() {
    }

    @Nullable
    public static Weather fetch() {
        Geo location = resolveLocation();
        if (location != null) {
            String url = "https://api.open-meteo.com/v1/forecast"
                    + "?latitude=" + String.format(Locale.US, "%.4f", location.latitude)
                    + "&longitude=" + String.format(Locale.US, "%.4f", location.longitude)
                    + "&current=temperature_2m,weather_code"
                    + "&hourly=temperature_2m,weather_code&forecast_days=2&timezone=auto";
            JSONObject root = getJson(url);
            JSONObject current = root == null ? null : root.optJSONObject("current");
            if (current != null) {
                double temperature = current.optDouble("temperature_2m", Double.NaN);
                if (!Double.isNaN(temperature)) {
                    int code = current.optInt("weather_code", -1);
                    return new Weather(
                            Math.round(temperature) + "°C",
                            conditionFor(code),
                            location.name,
                            code,
                            System.currentTimeMillis(),
                            parseHours(root, current.optString("time", "")));
                }
            }
        }
        return fetchFromWttr();
    }

    @Nullable
    private static Geo resolveLocation() {
        JSONObject ipWho = getJson("https://ipwho.is/");
        if (ipWho != null && ipWho.optBoolean("success", false)) {
            double latitude = ipWho.optDouble("latitude", Double.NaN);
            double longitude = ipWho.optDouble("longitude", Double.NaN);
            if (valid(latitude, longitude)) {
                return new Geo(latitude, longitude, label(ipWho.optString("city"),
                        ipWho.optString("region"), ipWho.optString("country")));
            }
        }

        JSONObject ipApi = getJson("https://ipapi.co/json/");
        if (ipApi != null && !ipApi.optBoolean("error", false)) {
            double latitude = ipApi.optDouble("latitude", Double.NaN);
            double longitude = ipApi.optDouble("longitude", Double.NaN);
            if (valid(latitude, longitude)) {
                return new Geo(latitude, longitude, label(ipApi.optString("city"),
                        ipApi.optString("region"), ipApi.optString("country_name")));
            }
        }

        JSONObject ipInfo = getJson("https://ipinfo.io/json");
        if (ipInfo != null) {
            String[] loc = ipInfo.optString("loc", "").split(",");
            if (loc.length == 2) {
                try {
                    double latitude = Double.parseDouble(loc[0]);
                    double longitude = Double.parseDouble(loc[1]);
                    if (valid(latitude, longitude)) {
                        return new Geo(latitude, longitude, label(ipInfo.optString("city"),
                                ipInfo.optString("region"), ipInfo.optString("country")));
                    }
                } catch (NumberFormatException ignored) {
                    // Try the next provider.
                }
            }
        }

        JSONObject freeIp = getJson("https://freeipapi.com/api/json");
        if (freeIp != null) {
            double latitude = freeIp.optDouble("latitude", Double.NaN);
            double longitude = freeIp.optDouble("longitude", Double.NaN);
            if (valid(latitude, longitude)) {
                return new Geo(latitude, longitude, label(freeIp.optString("cityName"),
                        freeIp.optString("regionName"), freeIp.optString("countryName")));
            }
        }

        JSONObject wttr = getJson("https://wttr.in/?format=j1");
        JSONArray nearest = wttr == null ? null : wttr.optJSONArray("nearest_area");
        JSONObject area = nearest == null ? null : nearest.optJSONObject(0);
        if (area != null) {
            double latitude = area.optDouble("latitude", Double.NaN);
            double longitude = area.optDouble("longitude", Double.NaN);
            if (valid(latitude, longitude)) {
                return new Geo(latitude, longitude, areaName(area));
            }
        }
        return null;
    }

    private static String areaName(JSONObject area) {
        JSONArray names = area.optJSONArray("areaName");
        JSONObject first = names == null ? null : names.optJSONObject(0);
        return first == null ? "" : first.optString("value", "").trim();
    }

    private static String label(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.trim().isEmpty()) {
                return candidate.trim();
            }
        }
        return "";
    }

    private static boolean valid(double latitude, double longitude) {
        return !Double.isNaN(latitude) && !Double.isNaN(longitude)
                && latitude >= -90 && latitude <= 90
                && longitude >= -180 && longitude <= 180;
    }

    @Nullable
    private static Weather fetchFromWttr() {
        String body = request("https://wttr.in/?format=%t%7C%C%7C%l");
        if (body == null || body.isEmpty() || body.startsWith("<")) return null;
        String[] parts = body.split("\\|", 3);
        if (parts.length < 2) return null;
        String temperature = parts[0].trim();
        String condition = parts[1].trim().toUpperCase(Locale.ROOT);
        String location = parts.length > 2 ? parts[2].trim() : "";
        if (temperature.isEmpty() || condition.isEmpty()) return null;
        if (temperature.startsWith("+")) temperature = temperature.substring(1);
        int code = codeForCondition(condition);
        List<Hour> hours = new ArrayList<>();
        hours.add(new Hour(
                new SimpleDateFormat("HH:mm", Locale.getDefault())
                        .format(new Date()),
                temperature,
                condition,
                code));
        return new Weather(temperature, condition, location, code,
                System.currentTimeMillis(), hours);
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
            connection.setRequestProperty("User-Agent", "CreamLauncher/1.0");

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
