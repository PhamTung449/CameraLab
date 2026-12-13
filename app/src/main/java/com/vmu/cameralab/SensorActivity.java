package com.vmu.cameralab;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.vmu.cameralab.databinding.ActivitySensorBinding;

import java.util.Locale;

public class SensorActivity extends AppCompatActivity implements SensorEventListener {

    private static final String[] DIRS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private ActivitySensorBinding binding;
    private SensorManager sm;
    private Sensor accel;
    private Sensor light;
    private Sensor rotationVector;

    private final float[] rotationMatrix = new float[9];
    private final float[] orientation = new float[3];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivitySensorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        int padLeft = binding.sensorRoot.getPaddingLeft();
        int padTop = binding.sensorRoot.getPaddingTop();
        int padRight = binding.sensorRoot.getPaddingRight();
        int padBottom = binding.sensorRoot.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(binding.sensorRoot, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(
                    padLeft + systemBars.left,
                    padTop + systemBars.top,
                    padRight + systemBars.right,
                    padBottom + systemBars.bottom
            );
            return insets;
        });

        binding.btnBack.setOnClickListener(v -> finish());

        // lay cac cam bien gia toc anh sang va la ban
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) {
            accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            light = sm.getDefaultSensor(Sensor.TYPE_LIGHT);
            rotationVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }

        if (accel == null) {
            binding.tvXyz.setText("Thiết bị không có gia tốc kế");
        }
        if (light == null) {
            binding.tvLight.setText("Thiết bị không có cảm biến ánh sáng");
        }
        if (rotationVector == null) {
            binding.tvCompass.setText("Thiết bị không có ROTATION_VECTOR");
        }
    }

    // dang ky lang nghe cam bien
    @Override
    protected void onResume() {
        super.onResume();
        if (sm == null) return;
        if (accel != null) {
            sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI);
        }
        if (light != null) {
            sm.registerListener(this, light, SensorManager.SENSOR_DELAY_UI);
        }
        if (rotationVector != null) {
            sm.registerListener(this, rotationVector, SensorManager.SENSOR_DELAY_UI);
        }
    }

    // huy lang nghe khi roi man hinh
    @Override
    protected void onPause() {
        super.onPause();
        if (sm != null) {
            sm.unregisterListener(this);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER) {
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            binding.tvXyz.setText(String.format(Locale.US, "x=%.2f  y=%.2f  z=%.2f", x, y, z));
        } else if (type == Sensor.TYPE_LIGHT) {
            float lux = event.values[0];
            binding.tvLight.setText(String.format(Locale.US, "Độ sáng: %.1f lx", lux));
        } else if (type == Sensor.TYPE_ROTATION_VECTOR) {
            // tinh goc la ban va xoay kim
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values);
            SensorManager.getOrientation(rotationMatrix, orientation);
            float azimuth = (float) Math.toDegrees(orientation[0]);
            azimuth = (azimuth + 360f) % 360f;
            int deg = Math.round(azimuth) % 360;
            String dir = DIRS[Math.round(azimuth / 45f) % 8];
            binding.tvCompass.setText(String.format(Locale.US, "Hướng: %d° (%s)", deg, dir));
            binding.imgCompass.setRotation(-azimuth);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
