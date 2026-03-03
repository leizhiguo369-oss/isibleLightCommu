package com.visiblelightcommu.vlc

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue

class MainActivity : AppCompatActivity() {

    private val TAG = "MainActivity"
    private val CAMERA_PERMISSION_REQUEST_CODE = 100

    private lateinit var textureView: TextureView
    private lateinit var oscilloscopeView: OscilloscopeView
    private lateinit var vlcWaveformView: VlcWaveformView
    private lateinit var exposureTimeSlider: SeekBar
    private lateinit var sensitivitySlider: SeekBar
    private lateinit var exposureTimeValue: TextView
    private lateinit var sensitivityValue: TextView
    private lateinit var binaryDataValue: TextView
    private lateinit var fpsValue: TextView
    private lateinit var carrierEnergyValue: TextView
    private lateinit var normalizedEnergyValue: TextView
    private lateinit var bitValue: TextView
    private lateinit var exposureHint: TextView

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var captureRequestBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var currentExposureTime: Long = 125L // Default 125μs (125,000ns)
    private var currentSensitivity: Int = 100 // Default ISO 100

    // FPS calculation variables
    private var frameCount: Int = 0
    private var lastFpsUpdateTime: Long = 0
    private var currentFps: Float = 0f
    
    // Binary data processing variables
    private val binaryDataQueue: BlockingQueue<Int> = ArrayBlockingQueue(16) // Store up to 16 bits
    private var brightnessThreshold: Float = 128f // Default threshold for binary conversion
    private var previousBinaryValue: Int = 0 // Track previous binary value to avoid rapid changes
    
    // Rolling shutter algorithm variables
    private var previousBrightness: Float = 0f // Track previous brightness for change detection
    private var brightnessHistory: MutableList<Float> = mutableListOf() // Store recent brightness values for smoothing
    private val historySize = 3 // Number of frames to average for stability (reduced for faster response)
    
    // Manchester decoding variables
    private val brightnessDataHistory: MutableList<FloatArray> = mutableListOf() // History of brightness data arrays
    private val smoothingWindowSize = 5 // Size of smoothing filter window
    private val historySizeForThreshold = 10 // Number of frames to use for dynamic threshold calculation
    private val edgeDetectionSensitivity = 0.05f // Sensitivity for edge detection (5%)
    private val blueIntensityThreshold = 20f // Minimum blue intensity to consider as signal

    // High-pass filter variables for removing low-frequency interference (60Hz-480Hz)
    private val highPassFilterAlpha = 0.9f // High-pass filter coefficient (0.9 = aggressive high-pass)
    private var previousRawValue: Float = 0f // Previous raw brightness value
    private var previousFilteredValue: Float = 0f // Previous filtered brightness value
    private val highPassWindowSize = 10 // Window size for high-pass filtering
    private val highPassBuffer: MutableList<Float> = mutableListOf() // Buffer for high-pass filter

    // FFT-based decoding variables
    private val fftSampleSize = 1024 // Number of samples for FFT (must be power of 2)
    private val carrierFrequencyIndex = 10 // Index for rolling shutter stripe frequency (typically low frequency)
    private val fftEnergyThreshold = 1000f // Threshold for energy detection (adjusted for rolling shutter)
    private val fftEnergyHighThreshold = 1200f // High threshold for bit=1 (hysteresis)
    private val fftEnergyLowThreshold = 800f // Low threshold for bit=0 (hysteresis)
    private val bitRate = 8000 // Bit rate: 8kHz
    private var fftMagnitudeBuffer: FloatArray = FloatArray(fftSampleSize / 2) // Store FFT magnitudes
    private var lastBitValue: Int = -1 // Track last decoded bit for debouncing
    private val bitDebounceCount = 5 // Number of consecutive same bits to confirm (increased for stability)
    private var bitDebounceCounter = 0 // Counter for debouncing
    private val energySmoothingWindow = 3 // Window size for energy smoothing
    private val energyBuffer: MutableList<Float> = mutableListOf() // Buffer for energy smoothing
    private val normalizedEnergyBuffer = FloatArray(3) // Buffer for 3-frame median filtering
    private var normalizedEnergyBufferIndex = 0

    // Frame sync and validation variables
    private val syncPattern = "11111111" // Sync pattern to search for
    private val binarySequence: MutableList<Int> = mutableListOf() // Store decoded binary sequence
    private val maxSequenceLength = 100 // Maximum sequence length to store
    private var lastValidData: String = "" // Last valid data that passed checksum
    private val checksumWindowSize = 8 // Window size for checksum calculation
    
    // Performance optimization variables
    private var processingThread: HandlerThread? = null // Separate thread for processing
    private var processingHandler: Handler? = null // Handler for processing thread
    private val dataBuffer: MutableList<FloatArray> = mutableListOf() // Buffer to avoid frequent object creation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        textureView = findViewById(R.id.textureView)
        oscilloscopeView = findViewById(R.id.oscilloscopeView)
        vlcWaveformView = findViewById(R.id.vlcWaveformView)
        exposureTimeSlider = findViewById(R.id.exposureTimeSlider)
        sensitivitySlider = findViewById(R.id.sensitivitySlider)
        exposureTimeValue = findViewById(R.id.exposureTimeValue)
        sensitivityValue = findViewById(R.id.sensitivityValue)
        binaryDataValue = findViewById(R.id.binaryDataValue)
        fpsValue = findViewById(R.id.fpsValue)
        carrierEnergyValue = findViewById(R.id.carrierEnergyValue)
        normalizedEnergyValue = findViewById(R.id.normalizedEnergyValue)
        bitValue = findViewById(R.id.bitValue)
        exposureHint = findViewById(R.id.exposureHint)

        setupSliders()
        startProcessingThread()

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                startBackgroundThread()
                requestCameraPermission()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                // Handle size changes if needed
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                // Not used
            }
        }
    }

    private fun setupSliders() {
        exposureTimeSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentExposureTime = progress.toLong()
                exposureTimeValue.text = progress.toString()
                updateCaptureRequest()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                // Not used
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                // Not used
            }
        })

        sensitivitySlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                currentSensitivity = progress
                sensitivityValue.text = progress.toString()
                updateCaptureRequest()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                // Not used
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                // Not used
            }
        })
    }

    private fun requestCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.CAMERA)) {
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.app_name))
                    .setMessage(getString(R.string.permission_camera_rationale))
                    .setPositiveButton(getString(R.string.permission_camera_settings)) { _, _ ->
                        // Open settings
                    }
                    .setNegativeButton(getString(R.string.permission_camera_cancel), null)
                    .show()
            } else {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST_CODE)
            }
        } else {
            openCamera()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                openCamera()
            } else {
                Toast.makeText(this, getString(R.string.permission_camera_denied), Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun openCamera() {
        val cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        val cameraId = cameraManager.cameraIdList[0] // Use first available camera

        try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                return
            }

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createCameraPreviewSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Error opening camera: ${e.message}")
        }
    }

    private fun createCameraPreviewSession() {
        val surfaceTexture = textureView.surfaceTexture
        surfaceTexture?.setDefaultBufferSize(1920, 1080) // Set buffer size

        val surface = Surface(surfaceTexture)
        val cameraId = (getSystemService(CAMERA_SERVICE) as CameraManager).cameraIdList[0]
        val characteristics = (getSystemService(CAMERA_SERVICE) as CameraManager).getCameraCharacteristics(cameraId)

        // Get sensor orientation
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0

        // Create ImageReader
        val width = 1920
        val height = 1080
        imageReader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage()
            image?.let {
                processImage(it)
                it.close()
            }
        }, backgroundHandler)

        captureRequestBuilder = cameraDevice?.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        captureRequestBuilder?.addTarget(surface)
        imageReader?.surface?.let {
            captureRequestBuilder?.addTarget(it)
        }

        // Set manual exposure and sensitivity
        captureRequestBuilder?.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.SENSOR_EXPOSURE_TIME, currentExposureTime * 1000L) // Convert to nanoseconds
        captureRequestBuilder?.set(CaptureRequest.SENSOR_SENSITIVITY, currentSensitivity)

        // Set manual focus to infinity
        captureRequestBuilder?.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.0f) // 0.0f = infinity focus

        // Disable ISP features to preserve VLC signal integrity
        captureRequestBuilder?.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
        captureRequestBuilder?.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_OFF)
        captureRequestBuilder?.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_OFF)

        cameraDevice?.createCaptureSession(
            listOf(surface, imageReader?.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    updateCaptureRequest()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.e(TAG, "Camera capture session configuration failed")
                }
            },
            backgroundHandler
        )
    }

    private fun updateCaptureRequest() {
        captureRequestBuilder?.let {builder ->
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, currentExposureTime * 1000L) // Convert to nanoseconds
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, currentSensitivity)

            // Keep manual focus settings
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.0f) // 0.0f = infinity focus

            // Disable all ISP post-processing algorithms to preserve VLC signal integrity
            // These settings do not affect SENSOR_EXPOSURE_TIME manual control
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            builder.set(CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF)
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
            builder.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_OFF)
            builder.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_OFF)

            captureSession?.setRepeatingRequest(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                        super.onCaptureCompleted(session, request, result)
                    }
                },
                backgroundHandler
            )
        }
    }

    private fun processImage(image: Image) {
        // Calculate FPS
        frameCount++
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastFpsUpdateTime >= 1000) { // Update FPS every second
            currentFps = frameCount * 1000f / (currentTime - lastFpsUpdateTime)
            frameCount = 0
            lastFpsUpdateTime = currentTime
            runOnUiThread {
                fpsValue.text = String.format("%.1f FPS", currentFps)
            }
        }

        // Get YUV planes
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yStride = yPlane.rowStride
        val uStride = uPlane.rowStride
        val vStride = vPlane.rowStride

        val yPixelStride = yPlane.pixelStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        // Calculate center column position for 1024-pixel sampling
        val centerX = image.width / 2
        val sampleSize = minOf(fftSampleSize, image.height)

        // Extract blue channel data from center column (1024 samples for FFT)
        val blueData = FloatArray(sampleSize)

        for (y in 0 until sampleSize) {
            // Calculate buffer positions for center column
            val yPos = y * yStride + centerX * yPixelStride
            val uvRow = y / 2 // UV plane has half the height of Y plane
            val uvCol = centerX / 2 // UV plane has half the width of Y plane
            val uPos = uvRow * uStride + uvCol * uPixelStride
            val vPos = uvRow * vStride + uvCol * vPixelStride

            // Get Y, U, V values
            val yValue = yBuffer.get(yPos).toInt() and 0xFF
            val u = uBuffer.get(uPos).toInt() and 0xFF
            val v = vBuffer.get(vPos).toInt() and 0xFF

            // Optimized blue channel extraction: directly use U channel which relates more to blue
            val blueComponent = (u - 128) * 1.772f // U channel directly corresponds to blue difference
            val b = yValue + blueComponent

            // Clamp values to 0-255
            blueData[y] = b.coerceIn(0f, 255f)
        }

        // Calculate average blue value of the center column
        val averageBlue = blueData.average().toFloat()

        // Blue intensity filtering: ignore weak signals
        if (averageBlue < blueIntensityThreshold) {
            runOnUiThread {
                oscilloscopeView.addDataPoint(averageBlue)
                updateBinaryDataDisplay()
            }
            return
        }

        // Send data to processing thread for FFT-based decoding
        processingHandler?.post {
            processBrightnessDataWithFFT(blueData, averageBlue)
        }
    }

    private fun processBrightnessData(blueData: FloatArray, averageBlue: Float) {
        // Apply smoothing filter to remove CMOS high-frequency noise
        // Step 1: Apply high-pass filter to remove low-frequency interference (60Hz-480Hz)
        // This filters out ambient light variations from screens, fluorescent lights, etc.
        // while preserving the high-frequency VLC signal (200kHz carrier)
        val highPassFilteredData = applyHighPassFilter(blueData)

        // Step 2: Apply aggressive high-pass filter for additional noise removal
        val aggressiveFilteredData = applyAggressiveHighPassFilter(highPassFilteredData)

        // Step 3: Apply smoothing filter to remove CMOS high-frequency noise
        val smoothedData = applySmoothingFilter(aggressiveFilteredData)

        // Calculate dynamic threshold based on historical data
        val dynamicThreshold = calculateDynamicThreshold(smoothedData)

        // Decode Manchester encoding
        val binaryValue = decodeManchester(smoothedData, dynamicThreshold)

        // Update waveform view with filtered data
        runOnUiThread {
            vlcWaveformView.updateData(smoothedData, dynamicThreshold)
            oscilloscopeView.addDataPoint(averageBlue)
        }

        // Process binary value
        if (binaryValue != -1) {
            // Add to binary sequence
            binarySequence.add(binaryValue)
            if (binarySequence.size > maxSequenceLength) {
                binarySequence.removeAt(0)
            }

            // Search for sync pattern
            val syncIndex = findSyncPattern()
            if (syncIndex != -1) {
                // Extract 16 bits after sync pattern
                val extractedData = extractDataAfterSync(syncIndex)
                if (extractedData != null) {
                    // Validate with checksum - commented out
                    // if (validateChecksum(extractedData)) {
                    // Update UI only if checksum passes
                    lastValidData = extractedData
                    runOnUiThread {
                        updateBinaryDataDisplay(extractedData)
                    }
                    // }
                }
            }
        }
    }

    private fun decodeManchester(data: FloatArray, threshold: Float): Int {
        // Calculate average brightness above and below threshold
        var aboveThresholdSum = 0f
        var belowThresholdSum = 0f
        var aboveCount = 0
        var belowCount = 0
        
        for (value in data) {
            if (value > threshold) {
                aboveThresholdSum += value
                aboveCount++
            } else {
                belowThresholdSum += value
                belowCount++
            }
        }
        
        val avgAbove = if (aboveCount > 0) aboveThresholdSum / aboveCount else threshold
        val avgBelow = if (belowCount > 0) belowThresholdSum / belowCount else threshold
        
        // Detect edge direction
        val edgeDetectionThreshold = (avgAbove - avgBelow) * edgeDetectionSensitivity
        
        // Calculate total change from beginning to end of frame
        val startValue = data[0]
        val endValue = data[data.size - 1]
        val totalChange = endValue - startValue
        
        // Determine binary value based on edge direction
        // Rising edge (low to high) = 1
        // Falling edge (high to low) = 0
        return if (Math.abs(totalChange) > edgeDetectionThreshold) {
            if (totalChange > 0) {
                1 // Rising edge: 0 -> 1
            } else {
                0 // Falling edge: 1 -> 0
            }
        } else {
            -1 // No significant edge detected
        }
    }

    private fun findSyncPattern(): Int {
        if (binarySequence.size < syncPattern.length) return -1
        
        val sequenceString = binarySequence.joinToString("")
        val index = sequenceString.indexOf(syncPattern)
        
        return if (index != -1) {
            index + syncPattern.length // Return position after sync pattern
        } else {
            -1
        }
    }

    private fun extractDataAfterSync(syncIndex: Int): String? {
        val remainingBits = binarySequence.size - syncIndex
        if (remainingBits < 16) return null // Need at least 16 bits
        
        val extractedBits = binarySequence.subList(syncIndex, syncIndex + 16)
        return extractedBits.joinToString("")
    }

    private fun validateChecksum(data: String): Boolean {
        if (data.length < 8) return false
        
        // Simple checksum: sum of first 8 bits should match last 8 bits
        val firstHalf = data.substring(0, 8)
        val secondHalf = if (data.length >= 16) data.substring(8, 16) else ""
        
        if (secondHalf.isEmpty()) return false
        
        val firstSum = firstHalf.count { it == '1' }
        val secondSum = secondHalf.count { it == '1' }
        
        // Checksum passes if the number of 1s in both halves are equal
        return firstSum == secondSum
    }

    private fun updateBinaryDataDisplay() {
        // Create binary string from queue
        val binaryString = binaryDataQueue.joinToString("").padStart(8, '0')
        // Update UI
        binaryDataValue.text = binaryString
    }

    private fun updateBinaryDataDisplay(data: String) {
        // Update UI with validated data
        binaryDataValue.text = data
    }

    /**
     * Apply smoothing filter to brightness data to remove CMOS high-frequency noise
     */
    private fun applySmoothingFilter(data: FloatArray): FloatArray {
        val smoothedData = FloatArray(data.size)

        for (i in data.indices) {
            var sum = 0f
            var count = 0

            // Calculate average over smoothing window
            for (j in -smoothingWindowSize/2..smoothingWindowSize/2) {
                val index = i + j
                if (index >= 0 && index < data.size) {
                    sum += data[index]
                    count++
                }
            }

            smoothedData[i] = sum / count
        }

        return smoothedData
    }

    /**
     * Apply high-pass filter to remove low-frequency interference (60Hz-480Hz)
     * This preserves high-frequency VLC signal (200kHz carrier) while filtering out
     * ambient light variations from screens, fluorescent lights, etc.
     */
    private fun applyHighPassFilter(data: FloatArray): FloatArray {
        val filteredData = FloatArray(data.size)

        // Calculate average as DC component (low-frequency baseline)
        val dcComponent = data.average().toFloat()

        for (i in data.indices) {
            // High-pass filter: y[n] = alpha * (y[n-1] + x[n] - x[n-1])
            // This effectively removes DC and low-frequency components
            val currentValue = data[i] - dcComponent // Remove DC offset first

            if (highPassBuffer.isEmpty()) {
                // First sample
                filteredData[i] = currentValue
            } else {
                // Apply high-pass filter
                val previousInput = if (i > 0) data[i-1] - dcComponent else highPassBuffer.last()
                val previousOutput = if (i > 0) filteredData[i-1] else previousFilteredValue

                // High-pass filter formula: y[n] = alpha * (y[n-1] + x[n] - x[n-1])
                filteredData[i] = highPassFilterAlpha * (previousOutput + currentValue - previousInput)
            }

            // Add to buffer for next frame processing
            if (highPassBuffer.size >= highPassWindowSize) {
                highPassBuffer.removeAt(0)
            }
            highPassBuffer.add(currentValue)
        }

        // Update previous values for next frame
        if (data.isNotEmpty()) {
            previousRawValue = data.last() - dcComponent
            previousFilteredValue = filteredData.last()
        }

        return filteredData
    }

    /**
     * Advanced high-pass filter using moving average subtraction
     * More aggressive removal of low-frequency components
     */
    private fun applyAggressiveHighPassFilter(data: FloatArray): FloatArray {
        val filteredData = FloatArray(data.size)
        val windowSize = minOf(20, data.size / 4) // Adaptive window size

        for (i in data.indices) {
            // Calculate local moving average (low-frequency component)
            var sum = 0f
            var count = 0
            val start = maxOf(0, i - windowSize / 2)
            val end = minOf(data.size, i + windowSize / 2 + 1)

            for (j in start until end) {
                sum += data[j]
                count++
            }

            val localAverage = if (count > 0) sum / count else data[i]

            // Subtract local average to get high-frequency component only
            filteredData[i] = data[i] - localAverage
        }

        return filteredData
    }

    /**
     * Calculate dynamic threshold based on historical brightness data
     */
    private fun calculateDynamicThreshold(data: FloatArray): Float {
        // Add current data to history
        brightnessDataHistory.add(data)
        if (brightnessDataHistory.size > historySizeForThreshold) {
            brightnessDataHistory.removeAt(0)
        }
        
        // Calculate median of all brightness values in history
        val allBrightnessValues = mutableListOf<Float>()
        for (historyData in brightnessDataHistory) {
            allBrightnessValues.addAll(historyData.toList())
        }
        
        if (allBrightnessValues.isEmpty()) {
            return 128f // Default threshold if no data
        }
        
        // Sort and find median
        allBrightnessValues.sort()
        val medianIndex = allBrightnessValues.size / 2
        return allBrightnessValues[medianIndex]
    }

    /**
     * Detect edges in brightness data and decode Manchester encoding
     * Rising edge (low to high) = 1
     * Falling edge (high to low) = 0
     */
    private fun detectEdgesAndDecodeManchester(data: FloatArray, threshold: Float): Int {
        // Calculate average brightness above and below threshold
        var aboveThresholdSum = 0f
        var belowThresholdSum = 0f
        var aboveCount = 0
        var belowCount = 0
        
        for (value in data) {
            if (value > threshold) {
                aboveThresholdSum += value
                aboveCount++
            } else {
                belowThresholdSum += value
                belowCount++
            }
        }
        
        val avgAbove = if (aboveCount > 0) aboveThresholdSum / aboveCount else threshold
        val avgBelow = if (belowCount > 0) belowThresholdSum / belowCount else threshold
        
        // Detect edge direction
        val edgeDetectionThreshold = (avgAbove - avgBelow) * edgeDetectionSensitivity
        
        // Calculate total change from beginning to end of frame
        val startValue = data[0]
        val endValue = data[data.size - 1]
        val totalChange = endValue - startValue
        
        // Determine binary value based on edge direction
        return if (Math.abs(totalChange) > edgeDetectionThreshold) {
            if (totalChange > 0) {
                1 // Rising edge: 0 -> 1
            } else {
                0 // Falling edge: 1 -> 0
            }
        } else {
            -1 // No significant edge detected
        }
    }

    private fun startProcessingThread() {
        processingThread = HandlerThread("ProcessingThread")
        processingThread?.start()
        processingThread?.looper?.let {
            processingHandler = Handler(it)
        }
    }

    private fun startBackgroundThread() {
        backgroundThread = HandlerThread("CameraBackground")
        backgroundThread?.start()
        backgroundThread?.looper?.let {
            backgroundHandler = Handler(it)
        }
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
            backgroundThread = null
            backgroundHandler = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Error stopping background thread: ${e.message}")
        }
    }

    override fun onPause() {
        super.onPause()
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.close()
        imageReader = null
        stopBackgroundThread()
        stopProcessingThread()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopBackgroundThread()
        stopProcessingThread()
    }

    private fun stopProcessingThread() {
        processingThread?.quitSafely()
        try {
            processingThread?.join()
            processingThread = null
            processingHandler = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Error stopping processing thread: ${e.message}")
        }
    }

    /**
     * Smooth energy values using moving average to reduce fluctuations
     * Returns the smoothed energy value
     */
    private fun smoothEnergy(energy: Float): Float {
        energyBuffer.add(energy)
        if (energyBuffer.size > energySmoothingWindow) {
            energyBuffer.removeAt(0)
        }
        return energyBuffer.average().toFloat()
    }

    /**
     * Apply 3-frame median filter to normalized energy
     */
    private fun applyMedianFilter(normalizedEnergy: Float): Float {
        // Add current value to buffer
        normalizedEnergyBuffer[normalizedEnergyBufferIndex] = normalizedEnergy
        normalizedEnergyBufferIndex = (normalizedEnergyBufferIndex + 1) % 3
        
        // Create a copy of the buffer and sort it
        val sortedBuffer = normalizedEnergyBuffer.copyOf()
        sortedBuffer.sort()
        
        // Return the median value
        return sortedBuffer[1] // Middle value in 3-element array
    }

    /**
     * Find dominant frequency in the FFT spectrum
     * Returns the dominant frequency in Hz (based on rolling shutter effect)
     */
    private fun findDominantFrequency(fftMagnitudes: FloatArray): Float {
        // For rolling shutter camera detecting 200kHz LED:
        // The actual frequency in FFT corresponds to stripe pattern frequency
        // which is much lower than 200kHz (typically in 0-5kHz range)
        val sampleRate = 48000f // Effective sample rate for FFT
        val frequencyResolution = sampleRate / fftSampleSize
        
        // Find index with maximum energy (skip DC component at index 0)
        var maxEnergy = 0f
        var dominantIndex = 0
        
        for (i in 1 until fftMagnitudes.size) {
            if (fftMagnitudes[i] > maxEnergy) {
                maxEnergy = fftMagnitudes[i]
                dominantIndex = i
            }
        }
        
        // Convert index back to frequency
        return dominantIndex * frequencyResolution
    }

    /**
     * Calculate energy sum around 200kHz (±5%)
     * For rolling shutter camera, 200kHz signal creates stripe pattern in image
     * We detect this by analyzing the frequency domain of pixel brightness variations
     */
    private fun calculateTargetFrequencyEnergy(fftMagnitudes: FloatArray): Float {
        // For rolling shutter effect with 200kHz LED:
        // - Frame rate: ~30fps
        // - Line readout time creates stripe pattern
        // - Stripe frequency appears in lower FFT bins
        // We search for peak energy in the first 100 bins (0-4.6kHz range)
        
        val searchRange = minOf(100, fftMagnitudes.size / 4)
        var peakEnergy = 0f
        var peakIndex = 0
        
        // Find the peak energy in the search range (skip DC component at index 0)
        for (i in 1 until searchRange) {
            if (fftMagnitudes[i] > peakEnergy) {
                peakEnergy = fftMagnitudes[i]
                peakIndex = i
            }
        }
        
        // Calculate energy sum around the peak (±5 bins for smoothing)
        val startBin = maxOf(1, peakIndex - 5)
        val endBin = minOf(fftMagnitudes.size - 1, peakIndex + 5)
        
        var energySum = 0f
        for (i in startBin..endBin) {
            energySum += fftMagnitudes[i]
        }
        
        return energySum
    }

    /**
     * FFT-based decoding using frequency domain analysis
     * This is the main function that replaces the old Manchester decoding
     */
    private fun processBrightnessDataWithFFT(blueData: FloatArray, averageBlue: Float) {
        // Step 1: Apply high-pass filter to remove low-frequency interference (60Hz-480Hz)
        val highPassFilteredData = applyHighPassFilter(blueData)

        // Step 2: Apply aggressive high-pass filter for additional noise removal
        val aggressiveFilteredData = applyAggressiveHighPassFilter(highPassFilteredData)

        // Step 3: Apply smoothing filter to remove CMOS high-frequency noise
        val smoothedData = applySmoothingFilter(aggressiveFilteredData)

        // Step 4: Perform FFT to convert to frequency domain
        val fftMagnitudes = performFFT(smoothedData)

        // Step 4.5: Find dominant frequency in the spectrum
        val dominantFreq = findDominantFrequency(fftMagnitudes)

        // Step 5: Calculate energy sum around 200kHz (±5%)
        val rawCarrierEnergy = calculateTargetFrequencyEnergy(fftMagnitudes)

        // Step 5.5: Apply energy smoothing to reduce fluctuations
        val smoothedCarrierEnergy = smoothEnergy(rawCarrierEnergy)

        // Step 6: Decode bit based on energy threshold
        val binaryValue = decodeBitFromEnergy(smoothedCarrierEnergy)

        // Step 7: Update waveform view with filtered data
        runOnUiThread {
            vlcWaveformView.updateData(smoothedData, smoothedCarrierEnergy / fftEnergyThreshold, dominantFreq)
            oscilloscopeView.addDataPoint(averageBlue)
            
            // Update FFT analysis UI
            carrierEnergyValue.text = "${smoothedCarrierEnergy.toInt()}"
            val normalizedEnergy = smoothedCarrierEnergy / fftEnergyThreshold
            val smoothedNormalizedEnergy = applyMedianFilter(normalizedEnergy)
            normalizedEnergyValue.text = "${String.format("%.2f", smoothedNormalizedEnergy)}"
            
            // Show bit value with color indication
            bitValue.text = when (binaryValue) {
                1 -> "1"
                0 -> "0"
                else -> "-"
            }
            
            // Change color based on energy state
            bitValue.setTextColor(
                when {
                    smoothedCarrierEnergy > fftEnergyHighThreshold -> Color.parseColor("#00FF00") // Green for high
                    smoothedCarrierEnergy < fftEnergyLowThreshold -> Color.parseColor("#FF0000") // Red for low
                    else -> Color.parseColor("#FFFF00") // Yellow for hysteresis zone
                }
            )
            
            // Adaptive exposure hint
            if (averageBlue > 200f) { // Adjust threshold based on testing
                exposureHint.text = "画面太亮，建议将曝光时间降低到60μs"
                exposureHint.setTextColor(Color.parseColor("#FF0000"))
            } else if (averageBlue < 50f) { // Too dark
                exposureHint.text = "画面太暗，建议增加曝光时间"
                exposureHint.setTextColor(Color.parseColor("#FFFF00"))
            } else {
                exposureHint.text = "曝光设置合适"
                exposureHint.setTextColor(Color.parseColor("#00FF00"))
            }
        }

        // Step 8: Process binary value with debouncing
        if (binaryValue != -1) {
            processBitWithDebouncing(binaryValue)
        }
    }

    /**
     * Perform Fast Fourier Transform (FFT) on input data
     * Uses Cooley-Tukey algorithm for O(n log n) complexity
     */
    private fun performFFT(data: FloatArray): FloatArray {
        val n = data.size
        if (n != fftSampleSize) {
            // Pad or truncate to match FFT size
            val paddedData = FloatArray(fftSampleSize)
            val copySize = minOf(n, fftSampleSize)
            for (i in 0 until copySize) {
                paddedData[i] = data[i]
            }
            return performFFTOnArray(paddedData)
        }
        return performFFTOnArray(data)
    }

    /**
     * Actual FFT implementation using Cooley-Tukey algorithm
     */
    private fun performFFTOnArray(data: FloatArray): FloatArray {
        val n = data.size
        val magnitudes = FloatArray(n / 2)

        // Convert to complex numbers (real and imaginary parts)
        val real = FloatArray(n)
        val imag = FloatArray(n)
        for (i in 0 until n) {
            real[i] = data[i]
            imag[i] = 0f
        }

        // Perform FFT
        fft(real, imag, n)

        // Calculate magnitudes
        for (i in 0 until n / 2) {
            magnitudes[i] = Math.sqrt((real[i] * real[i] + imag[i] * imag[i]).toDouble()).toFloat()
        }

        return magnitudes
    }

    /**
     * Recursive FFT implementation (Cooley-Tukey algorithm)
     */
    private fun fft(real: FloatArray, imag: FloatArray, n: Int) {
        if (n <= 1) return

        val half = n / 2

        // Split into even and odd
        val evenReal = FloatArray(half)
        val evenImag = FloatArray(half)
        val oddReal = FloatArray(half)
        val oddImag = FloatArray(half)

        for (i in 0 until half) {
            evenReal[i] = real[2 * i]
            evenImag[i] = imag[2 * i]
            oddReal[i] = real[2 * i + 1]
            oddImag[i] = imag[2 * i + 1]
        }

        // Recursive FFT
        fft(evenReal, evenImag, half)
        fft(oddReal, oddImag, half)

        // Combine
        for (k in 0 until half) {
            val tReal = Math.cos(-2 * Math.PI * k / n).toFloat() * oddReal[k] -
                          Math.sin(-2 * Math.PI * k / n).toFloat() * oddImag[k]
            val tImag = Math.sin(-2 * Math.PI * k / n).toFloat() * oddReal[k] +
                          Math.cos(-2 * Math.PI * k / n).toFloat() * oddImag[k]

            real[k] = evenReal[k] + tReal
            imag[k] = evenImag[k] + tImag
            real[k + half] = evenReal[k] - tReal
            imag[k + half] = evenImag[k] - tImag
        }
    }

    /**
     * Decode bit based on carrier frequency energy with hysteresis
     * Uses two thresholds to prevent oscillation around a single threshold
     * Returns 1 if energy exceeds high threshold, 0 if energy below low threshold, -1 if uncertain
     */
    private fun decodeBitFromEnergy(energy: Float): Int {
        if (energy > fftEnergyHighThreshold) {
            return 1 // Carrier present: bit = 1
        } else if (energy < fftEnergyLowThreshold) {
            return 0 // Carrier absent: bit = 0
        } else {
            // In hysteresis zone: maintain previous bit value if available
            return if (lastBitValue != -1) lastBitValue else -1
        }
    }

    /**
     * Process bit with debouncing to avoid rapid fluctuations
     * Ensures stable bit detection at 8kHz bit rate
     */
    private fun processBitWithDebouncing(bit: Int) {
        if (bit == lastBitValue) {
            bitDebounceCounter++
            if (bitDebounceCounter >= bitDebounceCount) {
                // Bit confirmed: add to sequence
                binarySequence.add(bit)
                if (binarySequence.size > maxSequenceLength) {
                    binarySequence.removeAt(0)
                }

                // Search for sync pattern
                val syncIndex = findSyncPattern()
                if (syncIndex != -1) {
                    // Extract 16 bits after sync pattern
                    val extractedData = extractDataAfterSync(syncIndex)
                    if (extractedData != null) {
                        // Update UI with decoded data
                        lastValidData = extractedData
                        runOnUiThread {
                            updateBinaryDataDisplay(extractedData)
                        }
                    }
                }

                // Reset counter
                bitDebounceCounter = 0
            }
        } else {
            // Bit changed: reset counter
            bitDebounceCounter = 0
            lastBitValue = bit
        }
    }
}
