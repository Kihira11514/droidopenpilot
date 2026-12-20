package dev.droidopenpilot.vision;

/** Offline bicycle model only. Its state has no connection to any vehicle interface. */
final class SteeringSimulation {
    // Angles in degrees at the front wheel. Positive right, like modeld.
    record Sample(double target, double wheel, double heading, double lateral,
                  double forward, double speed, double curvature) {
        // Constant-speed, fixed-wheel preview in the current vehicle frame. This is
        // independent of the neural plan, the past pose and any live steering angle.
        double x(double seconds) {
            double d=speed*seconds, half=.5*curvature*d;
            return d*sinc(half)*Math.cos(half);
        }
        double y(double seconds) {
            double d=speed*seconds, half=.5*curvature*d;
            return d*sinc(half)*Math.sin(half);
        }
    }
    private static double sinc(double x) {
        return Math.abs(x)<1e-8 ? 1 : Math.sin(x)/x;
    }
    private final double wheelbase;
    private double wheel, heading, lateral, forward;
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
        if (us<0 || us<=previous) return reset();
        double dt = previous < 0 ? .05 : (us-previous)*1e-6;
        previous = us;
        if (y==null || y.length<2063 || !(dt > 0 && dt <= .25 && speed >= 2.5 && speed < 85)) return reset();
        double k = curvature(y, legacy, speed);
        if (!Double.isFinite(k) || Math.abs(k) > .5) return reset();
        double target = Math.atan(k*wheelbase);
        double limit = Math.toRadians(25)*dt;
        wheel += Math.max(-limit,Math.min(limit,target-wheel));
        double actual=Math.tan(wheel)/wheelbase;
        double half=.5*speed*actual*dt;
        double distance=speed*dt*sinc(half);
        lateral += distance*Math.sin(heading+half);
        forward += distance*Math.cos(heading+half);
        heading += 2*half;
        return new Sample(Math.toDegrees(target),Math.toDegrees(wheel),heading,lateral,forward,speed,actual);
    }

    private Sample reset() {
        wheel = heading = lateral = forward = 0;
        return null;
    }
}
