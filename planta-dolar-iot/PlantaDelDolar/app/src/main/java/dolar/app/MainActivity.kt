package dolar.app

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var auth: FirebaseAuth
    private lateinit var dbRef: DatabaseReference
    private lateinit var btManager: BluetoothEsp32Manager

    private lateinit var tvBtStatus: TextView
    private lateinit var btnBtConectar: Button
    private lateinit var tvHumedad: TextView
    private lateinit var tvTemperatura: TextView
    private lateinit var tvEstado: TextView
    private lateinit var switchModo: Switch
    private lateinit var layoutManualPanel: LinearLayout
    private lateinit var layoutAutoPanel: LinearLayout
    private lateinit var tvLedManualEstado: TextView
    private lateinit var etUmbralMin: EditText
    private lateinit var etUmbralMax: EditText

    private var sensoresListener: ValueEventListener? = null
    private var controlListener: ValueEventListener? = null

    private var isUpdatingUI = false
    private var currentModo = "AUTO"
    private var currentLedManual = "NINGUNO"
    private var currentUmbralMin = 30
    private var currentUmbralMax = 75
    private var lastHistorialSaveMs = 0L

    private val btPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        if (granted) {
            conectarEsp32Bluetooth()
        } else {
            Toast.makeText(this, "Se requiere permiso Bluetooth para conectar la ESP32", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        auth = FirebaseAuth.getInstance()
        if (auth.currentUser == null) {
            goToLogin()
            return
        }

        dbRef = FirebaseDatabase.getInstance().reference

        tvBtStatus = findViewById(R.id.tvBtStatus)
        btnBtConectar = findViewById(R.id.btnBtConectar)
        tvHumedad = findViewById(R.id.tvHumedad)
        tvTemperatura = findViewById(R.id.tvTemperatura)
        tvEstado = findViewById(R.id.tvEstado)
        switchModo = findViewById(R.id.switchModo)
        layoutManualPanel = findViewById(R.id.layoutManualPanel)
        layoutAutoPanel = findViewById(R.id.layoutAutoPanel)
        tvLedManualEstado = findViewById(R.id.tvLedManualEstado)
        etUmbralMin = findViewById(R.id.etUmbralMin)
        etUmbralMax = findViewById(R.id.etUmbralMax)

        btManager = BluetoothEsp32Manager(
            context = this,
            onConnectionChanged = { connected, message ->
                tvBtStatus.text = "Bluetooth: $message"
                btnBtConectar.text = if (connected) "Desconectar" else "Conectar ESP32"
                if (connected) {
                    sincronizarControlHaciaEsp32()
                }
            },
            onTelemetryReceived = { json ->
                procesarTelemetriaEsp32(json)
            }
        )

        btnBtConectar.setOnClickListener {
            if (btManager.isConnected()) {
                btManager.disconnect()
            } else {
                solicitarPermisoYConectar()
            }
        }

        val btnLogout = findViewById<Button>(R.id.btnLogout)
        btnLogout.setOnClickListener {
            btManager.disconnect()
            auth.signOut()
            goToLogin()
        }

        // Listen to sensors (/planta_dolar/sensores)
        val sensoresRef = dbRef.child("planta_dolar").child("sensores")
        sensoresListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val humedad = snapshot.child("humedad").getValue(Double::class.java) ?: 0.0
                val temperatura = snapshot.child("temperatura").getValue(Double::class.java) ?: 0.0
                val estado = snapshot.child("estado").getValue(String::class.java) ?: "Desconocido"
                actualizarUISensores(humedad, temperatura, estado)
            }

            override fun onCancelled(error: DatabaseError) {
                Toast.makeText(this@MainActivity, "Error leyendo sensores: ${error.message}", Toast.LENGTH_SHORT).show()
            }
        }
        sensoresRef.addValueEventListener(sensoresListener!!)

        // Listen to control (/planta_dolar/control)
        val controlRef = dbRef.child("planta_dolar").child("control")
        controlListener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                currentModo = snapshot.child("modo").getValue(String::class.java) ?: "AUTO"
                currentLedManual = snapshot.child("led_manual").getValue(String::class.java) ?: "NINGUNO"
                currentUmbralMin = snapshot.child("umbral_min").getValue(Int::class.java) ?: 30
                currentUmbralMax = snapshot.child("umbral_max").getValue(Int::class.java) ?: 75

                isUpdatingUI = true
                if (currentModo == "MANUAL") {
                    switchModo.isChecked = true
                    layoutManualPanel.visibility = View.VISIBLE
                    layoutAutoPanel.visibility = View.GONE
                } else {
                    switchModo.isChecked = false
                    layoutManualPanel.visibility = View.GONE
                    layoutAutoPanel.visibility = View.VISIBLE
                }

                tvLedManualEstado.text = "LED Activo: $currentLedManual"

                if (!etUmbralMin.hasFocus()) etUmbralMin.setText(currentUmbralMin.toString())
                if (!etUmbralMax.hasFocus()) etUmbralMax.setText(currentUmbralMax.toString())
                isUpdatingUI = false

                if (btManager.isConnected()) {
                    sincronizarControlHaciaEsp32()
                }
            }

            override fun onCancelled(error: DatabaseError) {
                Toast.makeText(this@MainActivity, "Error leyendo control: ${error.message}", Toast.LENGTH_SHORT).show()
            }
        }
        controlRef.addValueEventListener(controlListener!!)

        // Switch Modo listener (AUTO <-> MANUAL)
        switchModo.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUI) return@setOnCheckedChangeListener
            val newModo = if (isChecked) "MANUAL" else "AUTO"
            currentModo = newModo
            btManager.sendCommand("MODO:$newModo")
            controlRef.child("modo").setValue(newModo)
                .addOnFailureListener { e ->
                    Toast.makeText(this, "Error al cambiar modo: ${e.message}", Toast.LENGTH_SHORT).show()
                }
        }

        // Manual LED buttons (ROJO, VERDE, AZUL, NINGUNO)
        findViewById<Button>(R.id.btnLedRojo).setOnClickListener {
            enviarLedManual(controlRef, "ROJO", "Luces: Encendidas (ROJO)")
        }
        findViewById<Button>(R.id.btnLedVerde).setOnClickListener {
            enviarLedManual(controlRef, "VERDE", "Luces: Encendidas (VERDE)")
        }
        findViewById<Button>(R.id.btnLedAzul).setOnClickListener {
            enviarLedManual(controlRef, "AZUL", "Luces: Encendidas (AZUL)")
        }
        findViewById<Button>(R.id.btnLedApagar).setOnClickListener {
            enviarLedManual(controlRef, "NINGUNO", "Luces: Apagadas")
        }

        // Guardar Umbrales de Humedad Aceptados
        findViewById<Button>(R.id.btnGuardarUmbrales).setOnClickListener {
            val minStr = etUmbralMin.text.toString().trim()
            val maxStr = etUmbralMax.text.toString().trim()

            if (minStr.isEmpty() || maxStr.isEmpty()) {
                Toast.makeText(this, "Complete ambos umbrales de humedad", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val min = minStr.toIntOrNull()
            val max = maxStr.toIntOrNull()

            if (min == null || max == null) {
                Toast.makeText(this, "Ingrese valores numéricos válidos", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            // Validacion estricta segun logica ESP32: 0 <= min < max <= 100
            if (min < 0 || max > 100 || min >= max) {
                Toast.makeText(
                    this,
                    "Umbrales inválidos: Asegúrese que 0 <= umbral_min < umbral_max <= 100",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }

            currentUmbralMin = min
            currentUmbralMax = max
            btManager.sendCommand("MIN:$min")
            btManager.sendCommand("MAX:$max")

            val updates = mapOf(
                "umbral_min" to min,
                "umbral_max" to max
            )
            controlRef.updateChildren(updates)
                .addOnSuccessListener {
                    Toast.makeText(this, "Umbrales de humedad guardados en Firebase", Toast.LENGTH_SHORT).show()
                }
                .addOnFailureListener { e ->
                    Toast.makeText(this, "Error al actualizar umbrales: ${e.message}", Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun enviarLedManual(controlRef: DatabaseReference, color: String, okMessage: String) {
        currentLedManual = color
        btManager.sendCommand("LED:$color")
        controlRef.child("led_manual").setValue(color)
            .addOnSuccessListener { Toast.makeText(this, okMessage, Toast.LENGTH_SHORT).show() }
            .addOnFailureListener { e -> Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show() }
    }

    private fun solicitarPermisoYConectar() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !btManager.hasConnectPermission()) {
            btPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
            return
        }
        conectarEsp32Bluetooth()
    }

    private fun conectarEsp32Bluetooth() {
        val adapter = btManager.getAdapter()
        if (adapter == null) {
            Toast.makeText(this, "Este dispositivo no tiene Bluetooth", Toast.LENGTH_LONG).show()
            return
        }
        if (!adapter.isEnabled) {
            Toast.makeText(this, "Activa el Bluetooth del teléfono e intenta nuevamente", Toast.LENGTH_LONG).show()
            return
        }

        val paired = btManager.getPairedDevices()
        if (paired.isEmpty()) {
            Toast.makeText(
                this,
                "Empareja primero '${BluetoothEsp32Manager.DEFAULT_DEVICE_NAME}' en Ajustes de Bluetooth",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val esp32 = paired.firstOrNull {
            try {
                it.name == BluetoothEsp32Manager.DEFAULT_DEVICE_NAME
            } catch (_: SecurityException) {
                false
            }
        }

        if (esp32 != null) {
            btManager.connect(esp32)
            return
        }

        val names = paired.map { device ->
            try {
                "${device.name ?: "Sin nombre"} (${device.address})"
            } catch (_: SecurityException) {
                device.address
            }
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Selecciona tu ESP32")
            .setItems(names) { _, which ->
                btManager.connect(paired[which])
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun sincronizarControlHaciaEsp32() {
        btManager.sendCommand("MODO:$currentModo")
        btManager.sendCommand("LED:$currentLedManual")
        btManager.sendCommand("MIN:$currentUmbralMin")
        btManager.sendCommand("MAX:$currentUmbralMax")
    }

    private fun procesarTelemetriaEsp32(json: JSONObject) {
        if (json.has("error")) {
            tvBtStatus.text = "Bluetooth: ${json.optString("error")}"
            return
        }

        if (!json.has("humedad") || !json.has("temperatura") || json.isNull("humedad") || json.isNull("temperatura")) {
            return
        }

        val humedad = json.optDouble("humedad", 0.0)
        val temperatura = json.optDouble("temperatura", 0.0)
        val estado = json.optString("estado", "Desconocido")

        actualizarUISensores(humedad, temperatura, estado)

        val payload = mapOf(
            "humedad" to humedad,
            "temperatura" to temperatura,
            "estado" to estado,
            "timestamp" to ServerValue.TIMESTAMP
        )

        dbRef.child("planta_dolar").child("sensores").updateChildren(payload)
            .addOnFailureListener { e ->
                tvBtStatus.text = "Bluetooth OK | Error Firebase: ${e.message}"
            }

        val now = System.currentTimeMillis()
        if (now - lastHistorialSaveMs >= 10_000L) {
            lastHistorialSaveMs = now
            dbRef.child("planta_dolar").child("historial").push().setValue(payload)
        }
    }

    private fun actualizarUISensores(humedad: Double, temperatura: Double, estado: String) {
        tvHumedad.text = "Humedad: $humedad %"
        tvTemperatura.text = "Temperatura: $temperatura °C"
        tvEstado.text = "Estado: $estado"

        when (estado.lowercase()) {
            "seco" -> tvEstado.setBackgroundColor(Color.parseColor("#D32F2F"))
            "ideal" -> tvEstado.setBackgroundColor(Color.parseColor("#388E3C"))
            "exceso" -> tvEstado.setBackgroundColor(Color.parseColor("#1976D2"))
            else -> tvEstado.setBackgroundColor(Color.parseColor("#757575"))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::btManager.isInitialized) {
            btManager.disconnect()
        }
        sensoresListener?.let {
            dbRef.child("planta_dolar").child("sensores").removeEventListener(it)
        }
        controlListener?.let {
            dbRef.child("planta_dolar").child("control").removeEventListener(it)
        }
    }

    private fun goToLogin() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }
}
