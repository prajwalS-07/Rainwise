package core;

import java.time.LocalDate;

public class RainFallRecord {
    private final LocalDate date;
    private final double mm;
    private final String location;

    public RainFallRecord(LocalDate date, double mm, String location) {
        if (date == null) throw new IllegalArgumentException("Rainfall date is required.");
        if (!Double.isFinite(mm) || mm < 0) throw new IllegalArgumentException("Rainfall must be a finite non-negative number.");
        if (location == null || location.isBlank() || location.length() > 160)
            throw new IllegalArgumentException("Location must contain 1 to 160 characters.");
        this.date = date;
        this.mm = mm;
        this.location = location.trim();
    }

    public LocalDate getDate() { return date; }
    public double getMm() { return mm; }
    public String getLocation() { return location; }
}
