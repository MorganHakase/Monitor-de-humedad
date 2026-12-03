# Monitor de Humedad IoT — Planta del Dólar

Sistema IoT para monitorear la humedad y temperatura de una planta mediante **ESP32 + DHT11**, con comunicación **Bluetooth clásico (SPP)** hacia una **app Android (`PlantaDelDolar`)** que actúa como puente en tiempo real hacia **Firebase Realtime Database**.

## Arquitectura

```text
[Sensor DHT11 + LEDs] ──► [ESP32 (Bluetooth SPP)] ──► [App Android PlantaDelDolar] ──► [Firebase Auth + RTDB]
     (GPIO 33, 25-27)       "PlantaDolar_ESP32"            (Puente + Control)          (/planta_dolar/*)
```

- **Firmware ESP32** (`esp32-firmware/dolar.app/dolar.app.ino`):
  - Lee humedad y temperatura del sensor **DHT11** (GPIO `33`) cada 3 segundos.
  - Controla tres LEDs indicadores según umbrales de humedad o modo manual:
    - **Rojo** (GPIO `25`): Seco (`humedad < umbral_min`)
    - **Verde** (GPIO `26`): Ideal (`umbral_min <= humedad <= umbral_max`)
    - **Azul** (GPIO `27`): Exceso (`humedad > umbral_max`)
  - Se anuncia por Bluetooth como **`PlantaDolar_ESP32`**, envía telemetría en formato JSON y recibe comandos (`MODO:AUTO`, `MODO:MANUAL`, `LED:ROJO|VERDE|AZUL|NINGUNO`, `MIN:<valor>`, `MAX:<valor>`, `STATUS`).

- **App Android** (`planta-dolar-iot/PlantaDelDolar`):
  - Autenticación de usuarios con **Firebase Authentication** (correo y contraseña).
  - Conexión Bluetooth SPP con `PlantaDolar_ESP32`.
  - Sincronización en tiempo real con **Firebase Realtime Database**:
    - `/planta_dolar/sensores`: estado actual (`humedad`, `temperatura`, `estado`, `timestamp`).
    - `/planta_dolar/historial`: registro histórico guardado cada 10 segundos.
    - `/planta_dolar/control`: configuración remota (`modo`, `led_manual`, `umbral_min`, `umbral_max`).

---

## Estructura del repositorio

```text
Monitor de humedad/
├── .gitignore
├── README.md
├── esp32-firmware/
│   └── dolar.app/
│       └── dolar.app.ino
└── planta-dolar-iot/
    └── PlantaDelDolar/
        ├── app/
        │   ├── google-services.json.example
        │   └── src/main/...
        ├── build.gradle.kts
        └── settings.gradle.kts
```

---

## Requisitos y configuración

### 1. Firmware ESP32
1. Instala **Arduino IDE** (o `arduino-cli`) con el núcleo **ESP32** (`esp32:esp32`).
2. Desde el Gestor de Librerías de Arduino, instala:
   - `DHT sensor library` (Adafruit)
   - `Adafruit Unified Sensor`
3. Conecta la ESP32 por USB (en Windows requiere el driver **Silicon Labs CP210x** si tu placa usa ese puente USB-UART).
4. Abre `esp32-firmware/dolar.app/dolar.app.ino`, selecciona tu placa (**ESP32 Dev Module**) y puerto COM, y sube el sketch.

### 2. App Android (`PlantaDelDolar`)
1. Crea un proyecto en **Firebase Console** con **Authentication** (Email/Password) y **Realtime Database**.
2. Descarga tu archivo `google-services.json` desde Firebase Console y colócalo en:
   `planta-dolar-iot/PlantaDelDolar/app/google-services.json`
   *(Puedes guiarte con `google-services.json.example`).*
3. Abre `planta-dolar-iot/PlantaDelDolar` en **Android Studio**, sincroniza Gradle y ejecuta la app en un dispositivo físico Android con Bluetooth.
4. Empareja **`PlantaDolar_ESP32`** desde los ajustes Bluetooth del teléfono, inicia sesión en la app y presiona **Conectar ESP32**.

---

## Medidas de seguridad aplicadas

- **Credenciales excluidas del repositorio:** `google-services.json`, keystores (`*.jks`, `*.keystore`), `local.properties` y archivos `.env` están ignorados en `.gitignore`.
- **Sin secretos en el código fuente:** Ni el firmware de la ESP32 ni el código Kotlin contienen contraseñas o claves API hardcodeadas.
- **Control de acceso en Firebase:** Se recomienda configurar las reglas de **Firebase Realtime Database** para permitir lectura/escritura únicamente a usuarios autenticados:
  ```json
  {
    "rules": {
      "planta_dolar": {
        ".read": "auth != null",
        ".write": "auth != null"
      }
    }
  }
  ```
- **Validación de entradas:** Tanto la ESP32 como la app Android validan rangos de umbrales (`0 <= umbral_min < umbral_max <= 100`) y modos permitidos (`AUTO` / `MANUAL`).
