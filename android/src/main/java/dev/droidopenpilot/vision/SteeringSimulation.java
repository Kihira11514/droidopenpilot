package dev.droidopenpilot.vision;

/** Offline bicycle model only. Its state has no connection to any vehicle interface. */
final class SteeringSimulation {
    record Sample(double target, double wheel, double heading, double lateral) {}
    private final double wheelbase;
    private double wheel, heading, lateral;
    private long previous = -1;

    SteeringSimulation(double meters) {
        if (!(meters >= 1.5 && meters <= 5)) throw new IllegalArgumentException("wheelbase");
        wheelbase = meters;
    }

    private static double curvature(float[] y, boolean legacy, double speed) {
        if (!legacy) return y[2062] / Math.pow(Math.max(2.5, speed), 2);
        // drive_helpers.get_curvature_from_plan for 200 ms, interpolated at MIN_STABLE_DELAY.
        double a = 10.*25/1024, b = 10.*36/1024;
        double psi = y[917+5*15+11] + (.3-a)/(b-a)*(y[917+6*15+11]-y[917+5*15+11]);
        return (2*psi/.3-y[917+14])/speed;
    }

    Sample step(float[] y, boolean legacy, long us, double speed) {
        double dt = previous < 0 ? .05 : (us-previous)*1e-6;
        previous = us;
        if (!(dt > 0 && dt <= .25 && speed >= 2.5 && speed < 85)) return reset();
        double k = curvature(y, legacy, speed);
        if (!Double.isFinite(k) || Math.abs(k) > .5) return reset();
        double target = Math.atan(k*wheelbase);
        double limit = Math.toRadians(25)*dt;
        wheel += Math.max(-limit,Math.min(limit,target-wheel));
        double turn = speed*Math.tan(wheel)*dt/wheelbase;
        lateral += speed*dt*Math.sin(heading+turn*.5);
        heading += turn;
        return new Sample(Math.toDegrees(target),Math.toDegrees(wheel),heading,lateral);
    }

    private Sample reset() {
        wheel = heading = lateral = 0;
        return null;
    }
}
