package satcol.risk;

/** The relative position of two objects in the encounter plane: its mean and covariance, in km. */
public record PlaneGaussian(
        double meanX, double meanY, double varX, double covXY, double varY) {

    public record Principal(
            double sigmaMajor, double sigmaMinor, double meanMajor, double meanMinor) {
        double aspectRatio() {
            return sigmaMajor / sigmaMinor;
        }

        /** The squared distance of the mean in standard deviations. */
        double mahalanobis2() {
            return meanMajor * meanMajor / (sigmaMajor * sigmaMajor)
                    + meanMinor * meanMinor / (sigmaMinor * sigmaMinor);
        }
    }

    public Principal principal() {
        double trace = varX + varY;
        double determinant = varX * varY - covXY * covXY;
        double spread = Math.sqrt(Math.max(0, trace * trace / 4 - determinant));
        double minor = trace / 2 - spread;
        if (minor <= 0) throw new IllegalArgumentException("covariance is not positive definite");
        double angle = .5 * Math.atan2(2 * covXY, varX - varY);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        return new Principal(
                Math.sqrt(trace / 2 + spread),
                Math.sqrt(minor),
                cos * meanX + sin * meanY,
                -sin * meanX + cos * meanY);
    }

    PlaneGaussian scaled(double k) {
        double k2 = k * k;
        return new PlaneGaussian(meanX, meanY, k2 * varX, k2 * covXY, k2 * varY);
    }

    double miss() {
        return Math.hypot(meanX, meanY);
    }
}
