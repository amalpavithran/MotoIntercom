package com.sanabria.motointercom.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import java.util.concurrent.CountDownLatch

/**
 * Cliente GATT sobre la misma conexión que el canal L2CAP. No se usa para datos: solo da el RSSI del enlace, el PHY y la
 * prioridad de conexión (intervalo corto = menos latencia). En el que inicia, además, abre la conexión pidiendo también
 * Coded PHY, cosa que el socket L2CAP solo no permite.
 */
@SuppressLint("MissingPermission")
class GattHandle : BluetoothGattCallback() {
    @Volatile var gatt: BluetoothGatt? = null
    @Volatile var connected = false
        private set
    @Volatile var rssi: Int? = null
        private set
    @Volatile var txPhy = 0
        private set
    @Volatile var rxPhy = 0
        private set

    /** Se libera al conectar o al fallar. */
    val settled = CountDownLatch(1)

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        connected = newState == BluetoothProfile.STATE_CONNECTED
        if (connected) g.readPhy()
        settled.countDown()
    }

    override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) this.rssi = rssi
    }

    override fun onPhyUpdate(g: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) = onPhy(txPhy, rxPhy, status)

    override fun onPhyRead(g: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) = onPhy(txPhy, rxPhy, status)

    private fun onPhy(tx: Int, rx: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            txPhy = tx
            rxPhy = rx
        }
    }

    fun close() {
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        connected = false
    }
}

internal class BluetoothLinkSocket(private val socket: BluetoothSocket) : LinkSocket {
    override val inputStream get() = socket.inputStream
    override val outputStream get() = socket.outputStream
    override val readSize get() = socket.maxReceivePacketSize
    override fun close() = socket.close()
}
