package satcol.propagate;

/** @param dvMps along the path; below zero to slow down */
public record Burn(int noradId, double atSec, double dvMps) {
    public Burn {
        if (!Double.isFinite(atSec) || atSec < 0)
            throw new IllegalArgumentException("A burn can't be before the start of the window");
        if (!Double.isFinite(dvMps) || dvMps == 0)
            throw new IllegalArgumentException("A burn needs a speed change");
    }
}
