package com.vmu.cameralab;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.widget.SeekBar;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraInfoUnavailableException;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.core.TorchState;
import androidx.camera.core.ZoomState;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.mlkit.vision.MlKitAnalyzer;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Observer;

import com.google.android.material.snackbar.Snackbar;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.vmu.cameralab.databinding.ActivityMainBinding;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements SensorEventListener {

    private static final String TAG = "CameraLab";
    private static final float SHAKE_THRESHOLD_G = 2.5f;
    private static final long SHAKE_GAP_MS = 1000;
    private static final String[] DIRS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private ActivityMainBinding binding;
    private ImageCapture imageCapture;
    private Camera camera;
    private CameraSelector selector = CameraSelector.DEFAULT_BACK_CAMERA;
    private ExecutorService cameraExecutor;
    private BarcodeScanner barcodeScanner;

    private SensorManager sm;
    private Sensor accel;
    private Sensor rotationVector;
    private final float[] rotationMatrix = new float[9];
    private final float[] orientation = new float[3];

    private long lastShake = 0;
    private boolean cameraStarted = false;
    private boolean hasCompass = false;
    private float currentAzimuth = 0f;
    private String currentDirection = "N";

    private final Observer<Integer> torchObserver = state -> {
        boolean isOn = state != null && state == TorchState.ON;
        binding.btnTorch.setText(isOn ? "Đèn: Bật" : "Đèn: Tắt");
    };

    private final Observer<ZoomState> zoomObserver = zoomState -> {
        if (zoomState != null) {
            binding.tvZoom.setText(String.format(Locale.US, "Zoom: %.1fx", zoomState.getZoomRatio()));
        }
    };

    // launcher xin quyen camera
    private final ActivityResultLauncher<String> requestCamera =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (granted) startCamera();
                        else showPermissionDenied();
                    });

    // launcher xin quyen luu anh cho android 9 tro xuong
    private final ActivityResultLauncher<String> requestStorage =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (granted) takePhoto();
                        else Toast.makeText(this, "Chưa có quyền lưu ảnh", Toast.LENGTH_SHORT).show();
                    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.overlay, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        // tao luong nen va bo quet ma qr
        cameraExecutor = Executors.newSingleThreadExecutor();
        BarcodeScannerOptions qrOptions = new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        barcodeScanner = BarcodeScanning.getClient(qrOptions);

        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) {
            accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            rotationVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        }
        if (rotationVector == null) {
            binding.tvCompass.setText("La bàn: không hỗ trợ");
        }

        binding.btnCapture.setOnClickListener(v -> takePhoto());

        // doi camera truoc sau
        binding.btnSwitch.setOnClickListener(v -> {
            selector = (selector == CameraSelector.DEFAULT_BACK_CAMERA)
                    ? CameraSelector.DEFAULT_FRONT_CAMERA
                    : CameraSelector.DEFAULT_BACK_CAMERA;
            startCamera();
        });

        // bat tat den flash
        binding.btnTorch.setOnClickListener(v -> {
            if (camera == null || !camera.getCameraInfo().hasFlashUnit()) return;
            Integer state = camera.getCameraInfo().getTorchState().getValue();
            camera.getCameraControl().enableTorch(state == null || state != TorchState.ON);
        });

        binding.btnSensor.setOnClickListener(v ->
                startActivity(new Intent(this, SensorActivity.class)));

        // keo thanh seekbar de zoom camera
        binding.seekZoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (camera != null && fromUser) {
                    camera.getCameraControl().setLinearZoom(progress / 100f);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        checkAndStart();
    }

    // dang ky lang nghe cam bien va tu bat camera neu da cap quyen
    @Override
    protected void onResume() {
        super.onResume();
        if (sm != null) {
            if (accel != null) {
                sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI);
            }
            if (rotationVector != null) {
                sm.registerListener(this, rotationVector, SensorManager.SENSOR_DELAY_UI);
            }
        }
        if (!cameraStarted && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    // huy dang ky cam bien de tiet kiem pin
    @Override
    protected void onPause() {
        super.onPause();
        if (sm != null) {
            sm.unregisterListener(this);
        }
    }

    // giai phong luong phan tich va bo quet qr
    @Override
    protected void onDestroy() {
        super.onDestroy();
        cameraExecutor.shutdown();
        if (barcodeScanner != null) {
            barcodeScanner.close();
        }
    }

    // xin quyen camera
    private void checkAndStart() {
        String p = Manifest.permission.CAMERA;
        if (ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else if (shouldShowRequestPermissionRationale(p)) {
            new AlertDialog.Builder(this)
                    .setTitle("Cần quyền Camera")
                    .setMessage("Ứng dụng cần camera để chụp ảnh và quét mã QR.")
                    .setPositiveButton("Đồng ý", (d, w) -> requestCamera.launch(p))
                    .setNegativeButton("Huỷ", (d, w) -> showPermissionDenied())
                    .setOnCancelListener(d -> showPermissionDenied())
                    .show();
        } else {
            requestCamera.launch(p);
        }
    }

    // xu ly khi nguoi dung tu choi quyen
    private void showPermissionDenied() {
        Snackbar.make(binding.getRoot(), "Chưa có quyền Camera", Snackbar.LENGTH_LONG)
                .setAction("Mở Cài đặt", v -> {
                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null));
                    startActivity(i);
                })
                .show();
        binding.btnCapture.setEnabled(false);
        binding.btnSwitch.setEnabled(false);
        binding.btnTorch.setEnabled(false);
        binding.seekZoom.setEnabled(false);
    }

    // khoi tao camerax va gan preview chup anh quet qr
    private void startCamera() {
        cameraStarted = true;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                ProcessCameraProvider provider = future.get();
                if (!provider.hasCamera(selector)) {
                    selector = (selector == CameraSelector.DEFAULT_BACK_CAMERA)
                            ? CameraSelector.DEFAULT_FRONT_CAMERA
                            : CameraSelector.DEFAULT_BACK_CAMERA;
                    Toast.makeText(this, "Không tìm thấy camera đã chọn", Toast.LENGTH_SHORT).show();
                    if (!provider.hasCamera(selector)) {
                        cameraStarted = false;
                        return;
                    }
                }

                if (camera != null) {
                    camera.getCameraInfo().getTorchState().removeObserver(torchObserver);
                    camera.getCameraInfo().getZoomState().removeObserver(zoomObserver);
                }

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(binding.previewView.getSurfaceProvider());

                imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();

                // quet ma qr bang mlkitanalyzer
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, new MlKitAnalyzer(
                        Collections.singletonList(barcodeScanner),
                        ImageAnalysis.COORDINATE_SYSTEM_ORIGINAL,
                        ContextCompat.getMainExecutor(this),
                        result -> {
                            List<Barcode> barcodes = result.getValue(barcodeScanner);
                            if (barcodes != null && !barcodes.isEmpty()) {
                                String raw = barcodes.get(0).getRawValue();
                                if (raw != null && !raw.isEmpty()) {
                                    binding.tvQr.setText("QR: " + raw);
                                }
                            }
                        }));

                provider.unbindAll();
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analysis);

                binding.btnCapture.setEnabled(true);
                binding.btnSwitch.setEnabled(true);
                binding.seekZoom.setEnabled(true);
                binding.seekZoom.setProgress(0);

                boolean hasFlash = camera.getCameraInfo().hasFlashUnit();
                binding.btnTorch.setEnabled(hasFlash);
                binding.btnTorch.setText(hasFlash ? "Đèn: Tắt" : "Không đèn");
                if (hasFlash) {
                    camera.getCameraInfo().getTorchState().observe(this, torchObserver);
                }
                camera.getCameraInfo().getZoomState().observe(this, zoomObserver);
            } catch (ExecutionException | InterruptedException | CameraInfoUnavailableException | IllegalArgumentException e) {
                cameraStarted = false;
                Log.e(TAG, "Không mở được camera", e);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    // tao ten file anh kem huong la ban
    private String buildPhotoName() {
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        if (hasCompass) {
            int deg = Math.round(currentAzimuth) % 360;
            return String.format(Locale.US, "IMG_%s_%s_%03d", time, currentDirection, deg);
        }
        return "IMG_" + time;
    }

    // cau hinh luu anh vao thu muc pictures/cameralab
    private ImageCapture.OutputFileOptions buildOutputOptions(String name) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/CameraLab");
        }
        return new ImageCapture.OutputFileOptions.Builder(
                getContentResolver(),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values).build();
    }

    // chup va luu anh
    private void takePhoto() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            checkAndStart();
            return;
        }
        if (imageCapture == null) return;
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        String name = buildPhotoName();
        imageCapture.takePicture(buildOutputOptions(name), ContextCompat.getMainExecutor(this),
                new ImageCapture.OnImageSavedCallback() {
                    @Override
                    public void onImageSaved(@NonNull ImageCapture.OutputFileResults r) {
                        Toast.makeText(MainActivity.this, "Đã lưu: " + name, Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(@NonNull ImageCaptureException e) {
                        Log.e(TAG, "Lỗi chụp ảnh: " + e.getImageCaptureError(), e);
                        Toast.makeText(MainActivity.this, "Lỗi chụp ảnh", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_ACCELEROMETER) {
            // cap nhat gia toc x y z va kiem tra lac
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            binding.tvXyz.setText(String.format(Locale.US, "x=%.1f y=%.1f z=%.1f", x, y, z));
            detectShake(x, y, z);
        } else if (type == Sensor.TYPE_ROTATION_VECTOR) {
            // tinh goc va huong la ban tu rotation vector
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values);
            SensorManager.getOrientation(rotationMatrix, orientation);
            float azimuth = (float) Math.toDegrees(orientation[0]);
            currentAzimuth = (azimuth + 360f) % 360f;
            int deg = Math.round(currentAzimuth) % 360;
            currentDirection = DIRS[Math.round(currentAzimuth / 45f) % 8];
            hasCompass = true;
            binding.tvCompass.setText(String.format(Locale.US, "La bàn: %d° (%s)", deg, currentDirection));
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    // phat hien lac may co debounce
    private void detectShake(float x, float y, float z) {
        float gX = x / SensorManager.GRAVITY_EARTH;
        float gY = y / SensorManager.GRAVITY_EARTH;
        float gZ = z / SensorManager.GRAVITY_EARTH;
        double gForce = Math.sqrt(gX * gX + gY * gY + gZ * gZ);
        long now = SystemClock.elapsedRealtime();
        if (gForce > SHAKE_THRESHOLD_G && now - lastShake > SHAKE_GAP_MS) {
            lastShake = now;
            onShake();
        }
    }

    private void onShake() {
        if (imageCapture == null) return;
        vibrate();
        takePhoto();
    }

    // rung phan hoi khi lac chup
    private void vibrate() {
        Vibrator vib;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            vib = vm != null ? vm.getDefaultVibrator() : null;
        } else {
            vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        }
        if (vib == null || !vib.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            int amp = vib.hasAmplitudeControl() ? 255 : VibrationEffect.DEFAULT_AMPLITUDE;
            VibrationEffect effect = VibrationEffect.createOneShot(200, amp);
            VibrationAttributes attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM);
            vib.vibrate(effect, attrs);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            int amp = vib.hasAmplitudeControl() ? 255 : VibrationEffect.DEFAULT_AMPLITUDE;
            vib.vibrate(VibrationEffect.createOneShot(200, amp));
        } else {
            vib.vibrate(200);
        }
    }
}
