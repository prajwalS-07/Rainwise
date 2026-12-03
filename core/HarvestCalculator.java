package core;

public class HarvestCalculator {
    public static double estimate(Building b,double rainFall){
        if (b == null) throw new IllegalArgumentException("Building is required.");
        if (!Double.isFinite(rainFall) || rainFall < 0) throw new IllegalArgumentException("Rainfall must be a finite non-negative number.");
        double estimate = b.getRoofArea() * rainFall * b.getRunOff();
        if (!Double.isFinite(estimate)) throw new IllegalArgumentException("Estimated harvest is outside the supported range.");
        return estimate;
    }
}
