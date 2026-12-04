package com.example;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;

public final class WeatherService {
    public record RainfallReading(String location, LocalDate date, double millimeters, String source) {}
    private record Coordinates(double latitude, double longitude, String place) {}

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12)).build();

    public RainfallReading getRainfall(String location, LocalDate date) throws IOException, InterruptedException {
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException("Add a city or town to the building before fetching rainfall.");
        }
        Coordinates coordinates = findCoordinates(location.trim());
        LocalDate today = LocalDate.now();
        if (date.isAfter(today.plusDays(15))) {
            throw new IllegalArgumentException("Weather forecasts are available up to 16 days ahead.");
        }

        boolean useForecast = !date.isBefore(today.minusDays(92));
        String baseUrl = useForecast
                ? "https://api.open-meteo.com/v1/forecast"
                : "https://archive-api.open-meteo.com/v1/archive";
        String timeRange = useForecast
                ? "&past_days=92&forecast_days=16"
                : "&start_date=" + date + "&end_date=" + date;
        String url = baseUrl + "?latitude=" + coordinates.latitude()
                + "&longitude=" + coordinates.longitude()
                + "&daily=rain_sum,showers_sum&timezone=auto" + timeRange;

        JsonObject weather = requestJson(url);
        checkApiError(weather);
        JsonObject daily = weather.getAsJsonObject("daily");
        if (daily == null || !daily.has("time") || !daily.has("rain_sum")) {
            throw new IOException("The weather service did not return daily rainfall for " + date + ".");
        }

        JsonArray dates = daily.getAsJsonArray("time");
        JsonArray rain = daily.getAsJsonArray("rain_sum");
        JsonArray showers = daily.has("showers_sum") ? daily.getAsJsonArray("showers_sum") : new JsonArray();
        for (int i = 0; i < dates.size(); i++) {
            if (date.toString().equals(dates.get(i).getAsString())) {
                if (missingAt(rain, i) && missingAt(showers, i)) {
                    throw new IOException("The weather service has no rainfall data for " + date + ".");
                }
                double rainMm = numberAt(rain, i);
                double showersMm = numberAt(showers, i);
                String source = useForecast ? "Open-Meteo forecast data" : "Open-Meteo historical weather data";
                return new RainfallReading(coordinates.place(), date, rainMm + showersMm, source);
            }
        }
        throw new IOException("No weather value was returned for " + date + ". Try another date.");
    }

    private Coordinates findCoordinates(String location) throws IOException, InterruptedException {
        // "Basavanagudi, Karnataka, India" -> search for "Basavanagudi", use the rest to pick the right match
        String[] parts = location.split(",");
        String name = parts.length == 0 ? "" : parts[0].trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Enter a city or town name, for example \"Pune, India\".");
        }
        String[] hints = new String[Math.max(0, parts.length - 1)];
        for (int i = 1; i < parts.length; i++) hints[i - 1] = parts[i].trim().toLowerCase();

        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8);
        JsonObject result = requestJson("https://geocoding-api.open-meteo.com/v1/search?name=" + encoded
                + "&count=10&language=en&format=json");
        checkApiError(result);
        JsonArray results = result.has("results") && result.get("results").isJsonArray()
                ? result.getAsJsonArray("results") : new JsonArray();
        if (results.isEmpty()) {
            throw new IOException("No location matched \"" + name + "\". Enter one town or city name, "
                    + "optionally followed by state or country, for example \"Pune, India\".");
        }

        JsonObject chosen = null;
        for (JsonElement element : results) {
            JsonObject candidate = element.getAsJsonObject();
            String text = (textOf(candidate, "name") + " " + textOf(candidate, "admin1") + " "
                    + textOf(candidate, "admin2") + " " + textOf(candidate, "admin3") + " "
                    + textOf(candidate, "country") + " " + textOf(candidate, "country_code")).toLowerCase();
            boolean matchesAll = true;
            for (String hint : hints) {
                if (!hint.isEmpty() && !text.contains(hint)) { matchesAll = false; break; }
            }
            if (matchesAll) { chosen = candidate; break; }
        }
        boolean guessed = false;
        if (chosen == null) { chosen = results.get(0).getAsJsonObject(); guessed = true; }

        String place = textOf(chosen, "name");
        String state = textOf(chosen, "admin1");
        String country = textOf(chosen, "country");
        if (!state.isEmpty() && !state.equals(place)) place += ", " + state;
        if (!country.isEmpty()) place += ", " + country;
        if (guessed) place += " (top match; nothing matched \"" + location.substring(location.indexOf(',') + 1).trim() + "\")";
        return new Coordinates(chosen.get("latitude").getAsDouble(), chosen.get("longitude").getAsDouble(), place);
    }

    private String textOf(JsonObject json, String key) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : "";
    }

    private JsonObject requestJson(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "Rainwise-Rainwater-Monitor/1.0")
                .GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Weather service returned HTTP " + response.statusCode() + ".");
        }
        try {
            return JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Weather service returned an unreadable response.", e);
        }
    }

    private void checkApiError(JsonObject json) throws IOException {
        if (json.has("error") && json.get("error").getAsBoolean()) {
            String reason = json.has("reason") ? json.get("reason").getAsString() : "Unknown API error";
            throw new IOException("Weather service: " + reason);
        }
    }

    private double numberAt(JsonArray values, int index) throws IOException {
        if (values == null || index >= values.size()) return 0;
        JsonElement value = values.get(index);
        if (value == null || value.isJsonNull()) return 0;
        double amount = value.getAsDouble();
        if (!Double.isFinite(amount) || amount < 0) throw new IOException("Weather service returned an invalid rainfall amount.");
        return amount;
    }

    private boolean missingAt(JsonArray values, int index) {
        return values == null || index >= values.size() || values.get(index) == null || values.get(index).isJsonNull();
    }
}