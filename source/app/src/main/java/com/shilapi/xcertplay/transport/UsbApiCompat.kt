package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbRequest
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

/*
 * USB API compatibility for old head-unit ROMs.
 *
 * Ported from DiPlay-Legacy-Android (GPL-3.0), shared/src/main/java/com/shilapi/xcertplay/
 * transport/UsbApiCompat.kt. Android 7 lacks the API 26 UsbRequest overloads and Android 4.4
 * lacks the API 21 UsbDeviceConnection helpers; calling those methods directly aborts the process.
 */

internal fun queueUsbRequest(request: UsbRequest, buffer: ByteBuffer): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        request.queue(buffer)
    } else {
        @Suppress("DEPRECATION")
        request.queue(buffer, buffer.remaining())
    }

internal fun waitForUsbRequest(connection: UsbDeviceConnection, timeoutMillis: Long): UsbRequest? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        connection.requestWait(timeoutMillis.coerceAtLeast(1))
    } else {
        connection.requestWait()
    }

internal fun selectUsbConfiguration(
    connection: UsbDeviceConnection,
    configuration: UsbConfiguration,
): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
    selectUsbConfiguration21(connection, configuration)
} else {
    connection.controlTransfer(
        UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_STANDARD,
        9,
        configuration.id,
        0,
        null,
        0,
        1_000,
    ) >= 0
}

internal fun selectUsbInterface(
    connection: UsbDeviceConnection,
    usbInterface: UsbInterface,
): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
    selectUsbInterface21(connection, usbInterface)
} else {
    connection.controlTransfer(
        UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_STANDARD or 1,
        11,
        usbInterface.alternateSetting,
        usbInterface.id,
        null,
        0,
        1_000,
    ) >= 0
}

@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private fun selectUsbConfiguration21(connection: UsbDeviceConnection, configuration: UsbConfiguration): Boolean =
    connection.setConfiguration(configuration)

@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private fun selectUsbInterface21(connection: UsbDeviceConnection, usbInterface: UsbInterface): Boolean =
    connection.setInterface(usbInterface)
