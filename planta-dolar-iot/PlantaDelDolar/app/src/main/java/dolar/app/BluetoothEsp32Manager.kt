package dolar.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

class BluetoothEsp32Manager(
    private val context: Context,
    private val onConnectionChanged: (connected: Boolean, statusMessage: String) -> Unit,
    private val onTelemetryReceived: (JSONObject) -> Unit
) {
    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        const val DEFAULT_DEVICE_NAME = "PlantaDolar_ESP32"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var workerThread: Thread? = null

    @Volatile
    private var running = false

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getAdapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    fun getPairedDevices(): List<BluetoothDevice> {
        if (!hasConnectPermission()) return emptyList()
        val adapter = getAdapter() ?: return emptyList()
        return try {
            adapter.bondedDevices?.toList() ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun isConnected(): Boolean = running && socket?.isConnected == true

    fun connect(device: BluetoothDevice) {
        if (!hasConnectPermission()) {
            notifyStatus(false, "Falta permiso Bluetooth")
            return
        }
        disconnect()

        val deviceName = try {
            device.name ?: device.address
        } catch (_: SecurityException) {
            device.address
        }

        notifyStatus(false, "Conectando a $deviceName...")
        running = true

        workerThread = Thread {
            try {
                try {
                    getAdapter()?.cancelDiscovery()
                } catch (_: SecurityException) {
                    // Ignorar si no tiene permiso BLUETOOTH_SCAN
                }

                val btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                btSocket.connect()
                socket = btSocket
                outputStream = btSocket.outputStream

                notifyStatus(true, "Conectado a $deviceName")

                val reader = BufferedReader(InputStreamReader(btSocket.inputStream))
                while (running) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                        try {
                            val json = JSONObject(trimmed)
                            mainHandler.post { onTelemetryReceived(json) }
                        } catch (_: Exception) {
                            // Ignorar líneas JSON incompletas
                        }
                    }
                }
            } catch (e: IOException) {
                if (running) {
                    notifyStatus(false, "Desconectado: ${e.message ?: "Error de conexión"}")
                }
            } catch (_: SecurityException) {
                notifyStatus(false, "Sin permiso Bluetooth")
            } finally {
                closeResources()
                if (running) {
                    running = false
                    notifyStatus(false, "Desconectado")
                }
            }
        }.apply {
            name = "ESP32-BT-Reader"
            start()
        }
    }

    fun sendCommand(command: String): Boolean {
        val out = outputStream ?: return false
        if (!isConnected()) return false
        return try {
            out.write((command.trim() + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
            true
        } catch (_: IOException) {
            false
        }
    }

    fun disconnect() {
        running = false
        closeResources()
        workerThread?.interrupt()
        workerThread = null
        notifyStatus(false, "Desconectado")
    }

    private fun closeResources() {
        try {
            outputStream?.close()
        } catch (_: IOException) {
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        outputStream = null
        socket = null
    }

    private fun notifyStatus(connected: Boolean, message: String) {
        mainHandler.post { onConnectionChanged(connected, message) }
    }
}
