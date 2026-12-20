package dev.droidopenpilot.vision;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.*;
import android.location.*;
import android.os.Handler;
import android.os.HandlerThread;

/** Time-align IMU and speed at exposure. Never log, store or transmit geographic coordinates. */
final class Motion implements SensorEventListener, LocationListener {
    private final HandlerThread thread = new HandlerThread("motion");
    private final SensorManager sensors;
    private final LocationManager location;
    private final Signals signals;
    private final Context context;

    Motion(Context context, Signals signals) {
        this.signals=signals;
        this.context=context;
        sensors=context.getSystemService(SensorManager.class);
        location=context.getSystemService(LocationManager.class);
        thread.start();
        try {
            Handler handler=new Handler(thread.getLooper());
            for (int type:new int[]{Sensor.TYPE_GYROSCOPE,Sensor.TYPE_ACCELEROMETER}) {
                Sensor s=sensors.getDefaultSensor(type);
                if (s!=null) sensors.registerListener(this,s,20000,handler);
            }
            gps();
        } catch (RuntimeException | OutOfMemoryError e) {
            close();
            throw e;
        }
    }

    void gps() {
        if (location!=null && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                ==PackageManager.PERMISSION_GRANTED && context.getSharedPreferences("vision",0).getBoolean("gps",false)) {
            try { location.requestLocationUpdates(LocationManager.GPS_PROVIDER,200,0,this,thread.getLooper()); }
            catch (SecurityException | IllegalArgumentException ignored) { signals.gnss.clear(); }
        }
    }
    @Override public void onSensorChanged(SensorEvent e) {
        float[] v=e.values;
        // Landscape rear camera: vertical axis is the short chassis axis (Android X).
        if (e.sensor.getType()==Sensor.TYPE_GYROSCOPE) signals.gyro.add(e.timestamp,v[0]);
        else signals.acceleration.add(e.timestamp,Math.sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2]));
    }
    @Override public void onAccuracyChanged(Sensor s,int value) {}
    @Override public void onLocationChanged(Location loc) {
        if (loc.hasSpeed() && loc.hasSpeedAccuracy() && loc.getSpeedAccuracyMetersPerSecond() <= 1.5f
                && loc.getSpeed()>=0 && loc.getSpeed()<85)
            signals.gnss.add(loc.getElapsedRealtimeNanos(),loc.getSpeed());
    }
    void close() {
        try { if (sensors!=null) sensors.unregisterListener(this); }
        catch (RuntimeException e) { android.util.Log.w(StereoCamera.TAG,"IMU close",e); }
        try { if (location!=null) location.removeUpdates(this); }
        catch (RuntimeException e) { android.util.Log.w(StereoCamera.TAG,"GNSS close",e); }
        finally { thread.quitSafely(); }
    }
}
