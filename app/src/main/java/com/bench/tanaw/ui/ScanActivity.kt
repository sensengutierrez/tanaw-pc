package com.bench.tanaw.ui

import com.journeyapps.barcodescanner.CaptureActivity

/**
 * QR capture screen that stays in portrait instead of forcing landscape (the
 * default zxing CaptureActivity opens sideways). Registered in the manifest with
 * android:screenOrientation="sensorPortrait".
 */
class ScanActivity : CaptureActivity()
