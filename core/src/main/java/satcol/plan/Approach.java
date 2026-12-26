package satcol.plan;

import satcol.risk.Risk;
import satcol.screen.Conjunction;
import satcol.screen.ObjectPair;

import java.util.List;

/** A close approach, reduced to what planning needs. {@code noradA} is the lower number. */
public record Approach(int noradA, int noradB, double tcaSec, double missKm, double speedKmS) {
    /** Two approaches of a pair this near in time are the same one before and after a burn. */
    public static final double SAME_SEC = 600;

    public Approach {
        if (noradA > noradB) {
            int swap = noradA;
            noradA = noradB;
            noradB = swap;
        }
    }

    static Approach of(Conjunction c) {
        return new Approach(c.noradA(), c.noradB(), c.tcaSec(), c.missKm(), c.speedKmS());
    }

    public boolean isSlow() {
        return speedKmS < Risk.SLOW_KMS;
    }

    public boolean has(int noradId) {
        return noradA == noradId || noradB == noradId;
    }

    public int other(int noradId) {
        return noradA == noradId ? noradB : noradA;
    }

    public ObjectPair pair() {
        return new ObjectPair(noradA, noradB);
    }

    /** The one nearest to a time, if it can be the same one; otherwise null. */
    public static Approach nearest(List<Approach> ofOnePair, double tcaSec) {
        Approach best = null;
        double least = SAME_SEC;
        for (Approach a : ofOnePair) {
            double apart = Math.abs(a.tcaSec - tcaSec);
            if (apart < least) {
                least = apart;
                best = a;
            }
        }
        return best;
    }
}
