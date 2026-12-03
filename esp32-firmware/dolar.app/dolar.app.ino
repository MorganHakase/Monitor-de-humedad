#include <BluetoothSerial.h>
#include <DHT.h>

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error "Bluetooth no está habilitado en la configuración de esta placa ESP32."
#endif

// ================= CONFIGURACIÓN BLUETOOTH =================
const char* BT_DEVICE_NAME = "PlantaDolar_ESP32";
BluetoothSerial SerialBT;

// ================= PINES DE HARDWARE =================
#define DHTPIN 33
#define DHTTYPE DHT11

const int PIN_LED_ROJO  = 25; // Seco (< umbralMin)
const int PIN_LED_VERDE = 26; // Ideal
const int PIN_LED_AZUL  = 27; // Exceso (> umbralMax)

DHT dht(DHTPIN, DHTTYPE);

unsigned long ultimoEnvio = 0;
const unsigned long INTERVALO_ENVIO = 3000; // 3 segundos

// Variables de estado
String modoActual = "AUTO";
String ledManual = "NINGUNO";
int umbralMin = 30;
int umbralMax = 75;
float ultimaHumedad = NAN;
float ultimaTemperatura = NAN;
String ultimoEstado = "Desconocido";
String bufferComando = "";

void setup() {
  Serial.begin(115200);

  pinMode(PIN_LED_ROJO, OUTPUT);
  pinMode(PIN_LED_VERDE, OUTPUT);
  pinMode(PIN_LED_AZUL, OUTPUT);
  apagarTodosLosLeds();

  dht.begin();

  if (!SerialBT.begin(BT_DEVICE_NAME)) {
    Serial.println("Error al iniciar Bluetooth.");
    while (true) {
      delay(1000);
    }
  }

  Serial.printf("Bluetooth iniciado. Empareja con: %s\n", BT_DEVICE_NAME);
  Serial.println("Comandos: MODO:AUTO | MODO:MANUAL | LED:ROJO|VERDE|AZUL|NINGUNO | MIN:<0-99> | MAX:<1-100> | STATUS");
}

void loop() {
  leerComandosBluetooth();

  if (millis() - ultimoEnvio >= INTERVALO_ENVIO) {
    ultimoEnvio = millis();

    float humedad = dht.readHumidity();
    float temperatura = dht.readTemperature();

    if (isnan(humedad) || isnan(temperatura)) {
      Serial.println("Error al leer el sensor DHT11.");
      if (SerialBT.hasClient()) {
        SerialBT.println("{\"error\":\"Error al leer el sensor DHT11\"}");
      }
      return;
    }

    ultimaHumedad = humedad;
    ultimaTemperatura = temperatura;
    ultimoEstado = evaluarYControlarLeds(humedad);

    enviarTelemetria();
  }
}

void leerComandosBluetooth() {
  while (SerialBT.available()) {
    char c = static_cast<char>(SerialBT.read());
    if (c == '\r') continue;
    if (c == '\n') {
      bufferComando.trim();
      if (bufferComando.length() > 0) {
        procesarComando(bufferComando);
        bufferComando = "";
      }
    } else if (bufferComando.length() < 64) {
      bufferComando += c;
    }
  }
}

void procesarComando(String cmd) {
  cmd.toUpperCase();

  if (cmd == "MODO:AUTO" || cmd == "MODO:MANUAL") {
    modoActual = cmd.substring(5);
    aplicarEstadoActual();
    SerialBT.println("OK MODO=" + modoActual);
  } else if (cmd == "LED:ROJO" || cmd == "LED:VERDE" || cmd == "LED:AZUL" || cmd == "LED:NINGUNO") {
    ledManual = cmd.substring(4);
    aplicarEstadoActual();
    SerialBT.println("OK LED=" + ledManual);
  } else if (cmd.startsWith("MIN:")) {
    int val = cmd.substring(4).toInt();
    if (val >= 0 && val < umbralMax) {
      umbralMin = val;
      aplicarEstadoActual();
      SerialBT.printf("OK MIN=%d\n", umbralMin);
    } else {
      SerialBT.println("ERR MIN invalido");
    }
  } else if (cmd.startsWith("MAX:")) {
    int val = cmd.substring(4).toInt();
    if (val > umbralMin && val <= 100) {
      umbralMax = val;
      aplicarEstadoActual();
      SerialBT.printf("OK MAX=%d\n", umbralMax);
    } else {
      SerialBT.println("ERR MAX invalido");
    }
  } else if (cmd == "STATUS") {
    enviarTelemetria();
  } else {
    SerialBT.println("ERR Comando desconocido");
  }
}

void aplicarEstadoActual() {
  if (!isnan(ultimaHumedad)) {
    ultimoEstado = evaluarYControlarLeds(ultimaHumedad);
  } else if (modoActual == "MANUAL") {
    controlarLedManual();
  }
}

void enviarTelemetria() {
  String json = "{";
  json += "\"humedad\":" + (isnan(ultimaHumedad) ? String("null") : String(ultimaHumedad, 1)) + ",";
  json += "\"temperatura\":" + (isnan(ultimaTemperatura) ? String("null") : String(ultimaTemperatura, 1)) + ",";
  json += "\"estado\":\"" + ultimoEstado + "\",";
  json += "\"modo\":\"" + modoActual + "\",";
  json += "\"led_manual\":\"" + ledManual + "\",";
  json += "\"umbral_min\":" + String(umbralMin) + ",";
  json += "\"umbral_max\":" + String(umbralMax);
  json += "}";

  Serial.println(json);
  if (SerialBT.hasClient()) {
    SerialBT.println(json);
  }
}

String evaluarYControlarLeds(float humedad) {
  String estado = "Ideal";

  if (humedad < umbralMin) estado = "Seco";
  else if (humedad > umbralMax) estado = "Exceso";

  if (modoActual == "AUTO") {
    if (estado == "Seco") encenderSolo(PIN_LED_ROJO);
    else if (estado == "Ideal") encenderSolo(PIN_LED_VERDE);
    else encenderSolo(PIN_LED_AZUL);
  } else {
    controlarLedManual();
  }
  return estado;
}

void controlarLedManual() {
  if (ledManual == "ROJO") encenderSolo(PIN_LED_ROJO);
  else if (ledManual == "VERDE") encenderSolo(PIN_LED_VERDE);
  else if (ledManual == "AZUL") encenderSolo(PIN_LED_AZUL);
  else apagarTodosLosLeds();
}

void encenderSolo(int pinActivo) {
  digitalWrite(PIN_LED_ROJO, pinActivo == PIN_LED_ROJO ? HIGH : LOW);
  digitalWrite(PIN_LED_VERDE, pinActivo == PIN_LED_VERDE ? HIGH : LOW);
  digitalWrite(PIN_LED_AZUL, pinActivo == PIN_LED_AZUL ? HIGH : LOW);
}

void apagarTodosLosLeds() {
  digitalWrite(PIN_LED_ROJO, LOW);
  digitalWrite(PIN_LED_VERDE, LOW);
  digitalWrite(PIN_LED_AZUL, LOW);
}
