# Arduinillo · Control de acceso para condominio

Maqueta para TI2042. La app Android y la API están escritas en Kotlin. MySQL 8.4 guarda los datos y phpMyAdmin permite revisar las tablas desde el navegador y la **NodeMCU V3 con ESP8266** ejecuta el sketch en Arduino IDE. La imagen anterior representa el montaje conceptual con un Uno. Para cablear la placa que tiene el equipo, usen la tabla de esta guía.

## 1. Arquitectura y flujos

```mermaid
flowchart LR
    R["Tarjeta o llavero RFID"] --> RC["RC522"]
    RC --> N["NodeMCU V3 · ESP8266"]
    N --> S["SG90 y aro LED"]
    N <-->|HTTPS · clave del dispositivo| API["API Kotlin en EC2"]
    API --> DB[("MySQL")]
    A["App Android Kotlin"] <-->|HTTPS · sesión del usuario| API
```

1. **RFID.** El RC522 entrega el UID a la NodeMCU. La placa consulta la API con su identificador de lector. Una credencial activa de un usuario activo genera una orden de apertura. La placa enciende el aro verde, mueve el servo y reporta la ejecución. Un rechazo enciende rojo y deja de solicitar apertura. El cierre automático corre localmente durante una caída de Wi‑Fi.
2. **Llavero digital.** El usuario autenticado toca **Usar mi llavero digital**. La API registra su identidad y encola una apertura para la barrera asignada a su departamento.
3. **Control manual.** El administrador elige **Abrir barrera** o **Cerrar barrera**. La API guarda el evento y encola la orden. La pantalla distingue la orden registrada de la confirmada por la placa. El firmware confirma que emitió la señal de posición del SG90. La medición física del brazo requeriría un sensor.
4. **Revisión.** Un residente autenticado puede tocar **Solicitar revisión de acceso**. El administrador de ese departamento tiene 30 segundos para resolver el intento identificado. **Permitir** encola la apertura y **Denegar** encola solo el indicador rojo. Una credencial RFID perdida, bloqueada o desconocida recibe un rechazo directo. Reservar las decisiones y el control manual al administrador, y usar una solicitud autenticada para la revisión, son decisiones del equipo pendientes de validación docente.

## 2. Montaje y pruebas físicas

Con las dos fuentes desconectadas, sitúen la NodeMCU sobre la ranura central y dejen accesibles los cabezales. Si la placa ocupa las filas laterales, dejen la NodeMCU fuera de la protoboard de 400 puntos y conecten sus pines con Dupont macho-hembra. Identifiquen físicamente el riel de **5 V externos** y el de **GND**. Revisen continuidad del riel si está dividido. Lleven los 3,3 V directamente al RC522.

```mermaid
flowchart LR
    USB["USB de datos"] --> MCU["NodeMCU V3"]
    MCU -->|"3V3 a VCC y RST · D0, D5, D6, D7"| RFID["RC522"]
    MCU -->|"D1"| SERVO["SG90"]
    MCU -->|"D2 a 1A"| LEVEL["74AHCT125"]
    LEVEL -->|"1Y · 330 Ω · DIN"| LED["Aro WS2812"]
    PS["Fuente externa 5 V"] --> SERVO
    PS --> LEVEL
    PS --> LED
    G["GND común"] --- MCU
    G --- PS
    G --- RFID
    G --- SERVO
    G --- LEVEL
    G --- LED
```

| Origen | Destino | Función |
|---|---|---|
| NodeMCU 3V3 | RC522 3.3V y RST | Alimentación y reset por software con `MFRC522::UNUSED_PIN` |
| D0 / GPIO16 | RC522 SDA/SS | Selección SPI |
| D5 / GPIO14 | RC522 SCK | Reloj SPI |
| D6 / GPIO12 | RC522 MISO | Datos hacia la placa |
| D7 / GPIO13 | RC522 MOSI | Datos hacia el lector |
| RC522 IRQ | Libre | El firmware consulta el lector |
| D1 / GPIO5 | Señal SG90 | Pulso de posición |
| D2 / GPIO4 | 74AHCT125 1A, pin 2 | Datos del aro |
| 74AHCT125 1Y, pin 3 | 330 Ω y después DIN del aro | Montar la resistencia cerca de DIN |
| 5 V externos | SG90 positivo, aro 5V, 74AHCT125 VCC pin 14 | Alimentación de actuadores y adaptador |
| GND común | NodeMCU, RC522, SG90, aro, 74AHCT125 pin 7 y negativo de la fuente | Referencia común |
| GND común | 74AHCT125 1OE pin 1 | Habilita el canal 1 |

- **74AHCT125 DIP.** Conecten los OE sin usar (4, 10, 13) a VCC, sus entradas A (5, 9, 12) a GND y dejen libres las salidas (6, 8, 11). Coloquen un cerámico de 100 nF entre pines 14 y 7 cerca del chip.
- **Aro.** Coloquen 500–1000 µF, de 6,3 V o más, entre 5 V y GND cerca del aro, positivo a 5 V. Usen DIN. La pauta pide 12 LED, el Excel cotiza 16. Ambos sketches tienen `LED_COUNT`. Usen 12 si así lo exige el docente.
- **Fuente y faltantes.** Confirmen cable USB de datos, tarjetas y llaveros compatibles, fuente regulada de 5 V, 74AHCT125, resistencia, ambos condensadores y soldadura o pines en el aro. Dimensionen la fuente con el máximo indicado para el aro y la corriente de pico del servo más margen. Por ejemplo, a 60 mA máximos por píxel, 16 consumirían hasta 0,96 A. Revisen el consumo del lote concreto antes de elegir la fuente. Dejen el positivo externo reservado para el servo, el aro y el adaptador. La NodeMCU se alimenta por USB. [Ficha SN74AHCT125](https://www.ti.com/lit/ds/symlink/sn74ahct125.pdf) · [Guía de alimentación de NeoPixels](https://learn.adafruit.com/adafruit-neopixel-uberguide/powering-neopixels)

En Arduino IDE instalen **ESP8266 by ESP8266 Community** y seleccionen **NodeMCU 1.0 (ESP-12E Module)**. Agreguen `https://arduino.esp8266.com/stable/package_esp8266com_index.json` en las URL del Gestor de placas. Instalen **MFRC522**, **Adafruit NeoPixel** y **ArduinoJson 7** en el Gestor de bibliotecas. Carguen `firmware/PruebaComponentes/PruebaComponentes.ino` y abran el monitor serie a 115200.

| Prueba | Acción | Comprobación |
|---|---|---|
| RFID | Enviar `r`, acercar y retirar tarjeta y llavero | Aparece un UID hex por presentación. Copiar sus ceros iniciales. |
| Servo | Enviar `c`, después `a`, después `c` | El brazo liviano alcanza cierre y apertura. Ajustar `CLOSED_US` / `OPEN_US` en ambos sketches. Calibrar inicialmente sin el brazo montado. |
| Aro | Enviar `v`, `x`, `o` | Se ve verde, rojo y apagado en toda la cantidad programada. |

## 3. Modelo de datos

```mermaid
erDiagram
    BARRIER ||--o{ DEPARTMENT : asignada
    ACCOUNT ||--o| DEPARTMENT : administra
    DEPARTMENT ||--o{ RESIDENT : tiene
    ACCOUNT ||--o| RESIDENT : representa
    ACCOUNT ||--o{ APP_SESSION : autentica
    ACCOUNT ||--o{ CREDENTIAL : posee
    ACCOUNT ||--o{ CREDENTIAL : registra
    DEPARTMENT ||--o{ CREDENTIAL : contiene
    BARRIER ||--o{ ACCESS_EVENT : registra
    DEPARTMENT o|--o{ ACCESS_EVENT : puede_ver
    CREDENTIAL o|--o{ ACCESS_EVENT : origina
    ACCOUNT o|--o{ ACCESS_EVENT : inicia
    ACCESS_EVENT ||--o| BARRIER_ORDER : genera
```

Cada departamento exige un `admin_id` único, obligatorio y referenciado. El administrador se crea junto con el departamento en una transacción. La app solo gestiona cuentas vinculadas como operadores del propio departamento, por lo que el administrador queda protegido. La baja lógica conserva las referencias históricas y cada evento guarda una copia del nombre visible. `credential.uid` es único y conserva bytes como texto hexadecimal en mayúsculas. Los eventos de un UID desconocido se guardan con el lector y sin departamento. Quedan en la base para auditoría y fuera del historial departamental.

El archivo `backend/src/main/resources/db/001_initial.sql` sirve para importar desde phpMyAdmin y para inicializar automáticamente la base al arrancar la API. `schema_migration` registra la versión aplicada. Los índices únicos de `access_event` deduplican solicitudes de la app por usuario y lecturas RFID por barrera.

## 4. Contrato de API

Usen `Content-Type: application/json` al enviar JSON. Android usa `Authorization: Bearer <token>` y el firmware `Authorization: Device <clave>`. Las marcas de tiempo son milisegundos desde el epoch. Las respuestas exitosas son HTTP 200.

| Método y ruta | Permiso | Entrada | Respuesta |
|---|---|---|---|
| GET /api/health | Público | — | `{"status":"ok"}` |
| POST /api/login | Público | `{"username":"ana","password":"..."}` | `{"token":"..."}` |
| POST /api/logout | Sesión | — | `{"ok":true}` |
| GET /api/dashboard | Sesión | — | `name`, `admin`, `department`, `barrier`, `events` |
| GET /api/users | Administrador | — | `{"items":[{"id":2,"username":"ana","name":"Ana","active":true,"admin":false}]}` |
| POST /api/users | Administrador | `{"username":"eva","name":"Eva","password":"..."}` | `{"id":5}` |
| PUT /api/users/{id} | Administrador | `{"name":"Eva P.","active":false}`, `password` opcional | `{"id":5}` |
| DELETE /api/users/{id} | Administrador | — | `{"id":5}` |
| GET /api/credentials | Administrador | — | `items` con `id`, `uid`, `kind`, `state`, `owner_id`, `owner_name`, `registered_by`, `owner_active` |
| POST /api/credentials | Administrador | `{"uid":"00A1B2C3","kind":"LLAVERO","state":"ACTIVO","owner_id":2}` | `{"id":1}` |
| PUT /api/credentials/{id} | Administrador | `{"state":"PERDIDO"}` | `{"id":1}` |
| POST /api/requests | Sesión. `ABRIR`/`CERRAR` solo administrador | `{"kind":"DIGITAL","request_id":"<UUID>"}`. También `REVISION`, `ABRIR`, `CERRAR`. | `{"id":"<UUID del evento>"}` |
| POST /api/events/{id}/decision | Administrador del departamento | `{"allow":true}` | `{"id":"<UUID del evento>"}` |
| POST /api/device/sync | Placa autenticada | `reader_id`, `position`, `uid` + `scan_id` opcionales, `ack_id` opcional | `scan_result`, `order` y `ack_id` cuando corresponden |

Ejemplo de lectura y orden:

```json
{"reader_id":"entrada","position":"CERRADA","uid":"00:A1:B2:C3","scan_id":"64c214ee-2088-48d9-83d0-34bf8934d5a8"}
```

```json
{"scan_result":"PERMITIDO","order":{"id":"7c9d60be-de7e-4d25-ae7b-01f7e41d5559","position":"ABIERTA","expires_at":1800000005000}}
```

El firmware envía el ID como `ack_id` en la consulta siguiente junto a la posición vigente. La API devuelve el mismo `ack_id` como recibo. Una orden en cola dura 20 segundos, o 5 segundos si proviene de RFID. La entrega se registra bajo bloqueo de la fila de la barrera. Repetir la misma solicitud conserva el mismo evento y el backend entrega la orden como máximo una vez. Si se pierde la respuesta que contenía la orden, el panel muestra su vencimiento. La operación se solicita otra vez con una nueva acción consciente del usuario. Para los rechazos RFID el lector recibe `DENEGADO` y no recibe ninguna orden en esa respuesta.

El dashboard contiene `barrier.id`, `barrier.position`, `barrier.last_seen`, `barrier.online`, más los 100 eventos recientes del departamento. Cada evento incluye `id`, `source`, `result`, `actor_name`, `created_at` y, si aplica, `uid`, `reason`, `decided_by`, `expires_at`, `order_state`, `order_position`, `order_expires_at`, `confirmed_at`. Los campos opcionales se omiten cuando faltan. La placa consulta aproximadamente cada 1,2 segundos y Android cada 1,8 segundos en primer plano. Ocho segundos sin reporte marcan la placa como desconectada.

Los errores devuelven `{"error":"mensaje"}`. 400 dato inválido, 401 sesión o clave inválida, 403 rol insuficiente, 404 recurso ausente o fuera del departamento, 405 método inválido, 409 UID/usuario duplicado o intento resuelto/vencido, 413 tamaño excesivo, 415 formato incorrecto, 429 demasiados logins simultáneos, 503 base de datos no disponible.

## 5. Archivos y dependencias

```text
app/src/main/
  java/com/example/arduinillo/AccessApi.kt      Cliente HTTP y JSON de Android
  java/com/example/arduinillo/MainActivity.kt  Login y pantallas según rol, con sondeo automático
  AndroidManifest.xml                          Permiso de Internet
app/src/debug/                                 HTTP de desarrollo solo en loopback/emulador
backend/
  .env.example                                 Configuración externa
  build.gradle.kts                             Módulo Kotlin/JVM
  src/main/kotlin/condominio/
    Server.kt                                  Entrada HTTP y rutas
    Database.kt                                JDBC, transacciones y migración
    Security.kt                                PBKDF2, tokens aleatorios y hash de tokens
    Inputs.kt                                  Validación de campos
    Accounts.kt                                Sesiones, usuarios, credenciales y datos demo
    Access.kt                                  Validación RFID, órdenes y confirmaciones
  src/main/resources/db/001_initial.sql         Esquema MySQL
firmware/
  Barrera/Barrera.ino                          Firmware Wi-Fi y actuadores
  Barrera/BarreraSecrets.example.h              Plantilla Wi-Fi, API, CA y clave de placa
  PruebaComponentes/PruebaComponentes.ino        Diagnóstico local por monitor serie
```

La API usa JDK 17 o posterior, Gson y MySQL Connector/J. Android usa las dependencias de AndroidX del proyecto. La sesión se conserva en memoria hasta cerrar la app o finalizar la sesión.

## 6. Firmware de la NodeMCU

`Barrera.ino` usa SPI, lee el UID y lo compara con la última credencial presente. Retirar el llavero durante al menos 350 ms permite un nuevo intento. HTTPS valida el certificado con BearSSL y necesita una hora válida obtenida por NTP. Una respuesta ausente, inválida o vencida durante una lectura impide una apertura nueva. La placa consulta por órdenes y reintenta la conexión Wi‑Fi. El temporizador local usa `millis()` y un `Ticker` para seguir cerrando durante esperas de red. [BearSSL para ESP8266](https://arduino-esp8266.readthedocs.io/en/3.1.2/esp8266wifi/bearssl-client-secure-class.html)

## 7. App Android

Para editar la interfaz, abran los archivos de `app/src/main/res/layout` en **Design** o **Split** en Android Studio. `activity_login.xml` contiene el formulario de acceso y `activity_main.xml` contiene el panel. Los archivos `screen_*`, `dialog_*` y `row_*` definen las pantallas, formularios y filas reutilizables. Kotlin usa View Binding para cargar esos layouts y conectar los controles con la API.

Los cuadros para desactivar o eliminar usuarios y para restringir credenciales usan Bootstrap 5.3.9 desde `app/src/main/assets/confirmation`. El contenido del cuadro se carga desde el APK. La solicitud a la API se envía cuando se pulsa la acción de confirmación.

- **Administrador.** Login, barrera, historial, permitir/denegar solicitudes, abrir/cerrar, alta/modificación/baja de operadores y registro/estado de credenciales.
- **Operador.** Login, barrera, historial del departamento, llavero digital y solicitud de revisión. La API también chequea el rol y el departamento en cada operación.
- El panel señala si la placa está conectada y muestra última posición confirmada. Un evento puede figurar como permitido mientras su orden espera confirmación. Revisen el estado de la orden para saber qué respondió la placa.

## 8. Ejecución desde Windows y puesta en marcha en AWS

### Windows con WampServer y phpMyAdmin

1. Inicien **Apache** y **MySQL 8.4** desde WampServer. Abran [phpMyAdmin en localhost](http://localhost/phpmyadmin/) y elijan el servidor **MySQL** del puerto **3306** si aparece un selector. Inicien sesión con su cuenta administradora de MySQL.
2. En **Bases de datos**, creen `arduinillo` con cotejamiento `utf8mb4_0900_as_cs`. Seleccionen esa base, abran **Importar**, elijan `backend/src/main/resources/db/001_initial.sql` y pulsen **Importar**. Deben aparecer tablas como `credential`, `access_event` y `barrier_order`. Si la base está vacía, la API también puede crear las tablas al iniciar.
3. En la pestaña **SQL** de phpMyAdmin, ejecuten estas sentencias con su cuenta administradora. Sustituyan el marcador por una clave propia.

```sql
CREATE USER 'arduinillo'@'127.0.0.1' IDENTIFIED BY 'CAMBIAR_POR_UNA_CLAVE_PROPIA';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, REFERENCES
ON arduinillo.* TO 'arduinillo'@'127.0.0.1';
```

4. Copien `backend/.env.example` a `backend/.env`. Mantengan `DB_URL=jdbc:mysql://127.0.0.1:3306/arduinillo` y pongan la clave del usuario de MySQL en `DB_PASSWORD`. Elijan claves demo de al menos 10 caracteres. Con **PowerShell 7**, generen `DEVICE_KEY` usando `[Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32))`. Usen ese valor en el backend y el sketch, y guarden las claves fuera de Git.
5. Desde la raíz, con el JDK de Android Studio en `JAVA_HOME`, ejecuten:

```powershell
.\gradlew.bat :backend:installDist :app:assembleDebug
.\backend\build\install\backend\bin\backend.bat seed
.\backend\build\install\backend\bin\backend.bat
```

6. Comprueben `Invoke-RestMethod http://127.0.0.1:8080/api/health`. Debe devolver `status = ok`. Las cuentas demo son `admin204`, `ana`, `admin305` y `diego`. El UID ficticio `00A1B2C3` permite probar la API. En phpMyAdmin, la pestaña **Examinar** de `credential` permite ver ese UID y su estado después de cargar los datos demo. Para la maqueta, registren el UID real mostrado en Arduino IDE.
7. Con un teléfono Android en depuración USB, seleccionen el dispositivo en Android Studio y pulsen **Run**. Para probar localmente por USB, ejecuten `adb reverse tcp:8080 tcp:8080` y usen `http://127.0.0.1:8080` en la pantalla de login de la compilación debug. Debe poder iniciar sesión y mostrar **Placa desconectada** mientras el ESP8266 no se conecte.

### EC2 por HTTPS

1. Creen una EC2 Ubuntu 24.04 con dirección estable y un dominio o subdominio que apunte a ella. En el grupo de seguridad permitan TCP 443 y 80 para HTTPS y la emisión del certificado. Limiten SSH a la IP del equipo. Configuren MySQL con `bind-address = 127.0.0.1` y mantengan el puerto 8080 de la API en loopback. [Grupos de seguridad EC2](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/security-group-rules-reference.html)
2. En EC2, instalen `openjdk-21-jre-headless`, `caddy` y `mysql-server`. Para MySQL, agreguen el repositorio APT oficial y seleccionen **MySQL 8.4 LTS** antes de instalar `mysql-server`. Desde el cliente `mysql` con una cuenta administradora, creen la base con `CREATE DATABASE arduinillo CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs;` y ejecuten el `CREATE USER` y `GRANT` del paso de Windows. Transfieran por SSH el contenido de `backend/build/install/backend` a `/opt/arduinillo`. Copien la plantilla a `/opt/arduinillo/.env`, completen los datos de EC2 y limiten su lectura al usuario del servicio. Desde esa carpeta, ejecuten `bin/backend seed` una vez como el usuario del servicio. [Guía oficial del repositorio MySQL APT](https://dev.mysql.com/doc/mysql-apt-repo-quick-guide/en/)
3. Definan `/etc/systemd/system/arduinillo.service` con un usuario dedicado existente que pueda leer esa carpeta:

```ini
[Unit]
Description=API Arduinillo
After=network-online.target mysql.service
Wants=network-online.target

[Service]
User=arduinillo
WorkingDirectory=/opt/arduinillo
ExecStart=/opt/arduinillo/bin/backend
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

4. Habiliten el servicio con `sudo systemctl daemon-reload` y `sudo systemctl enable --now arduinillo`. En `/etc/caddy/Caddyfile`, sustituyan el dominio de ejemplo y ejecuten `sudo systemctl reload caddy`. [Caddy reverse_proxy](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy)

```caddyfile
iot.ejemplo.cl {
    reverse_proxy 127.0.0.1:8080
}
```

5. Comprueben `https://<dominio>/api/health` con el teléfono y luego ingresen ese dominio HTTPS en la app. El servicio publica el historial por HTTPS y MySQL escucha en loopback. phpMyAdmin se usa en WampServer para la base local. En EC2, los registros se pueden comprobar desde una sesión SSH con el cliente `mysql`.
6. Copien `BarreraSecrets.example.h` a `BarreraSecrets.h`. Completen Wi‑Fi de 2,4 GHz, dominio HTTPS, `entrada`, la clave del backend y el certificado raíz PEM de la CA que firmó la cadena HTTPS del dominio. Obtengan el PEM de la CA oficial y comprueben que corresponda a la cadena del servidor. Requieran acceso a DNS, NTP y HTTPS desde la red de la NodeMCU. Carguen `Barrera.ino` y confirmen **Placa conectada · Última posición confirmada: Cerrada** en la app.
7. Desde el teléfono, registren un llavero real para Ana y ejecuten el caso válido seguido del caso perdido en la matriz.

## 9. Matriz de pruebas

| Acción | Maqueta | AWS/MySQL | Android |
|---|---|---|---|
| UID activo conocido | Verde, abre | Evento permitido y orden confirmada | Muestra nombre, hora y confirmación |
| Mantener llavero apoyado | Una apertura | Un evento por presentación | El historial no crece con cada consulta |
| UID desconocido | Rojo, sigue cerrada | Evento denegado con lector y UID, sin departamento | No se publica en historiales de residentes |
| UID bloqueado | Rojo, sigue cerrada | Rechazo `BLOQUEADO` | Aparece rechazo con titular en su departamento |
| Marcar perdido desde la app y presentar el mismo llavero | Rojo en la próxima lectura | Estado `PERDIDO` y evento denegado | Actualiza historial sin refrescar manualmente |
| Baja o desactivación del titular | Rojo | `USUARIO_INACTIVO`, historial anterior conservado | Sesión del operador revocada |
| Operador intenta endpoint de gestión o admin modifica un ID de otro departamento | Sin cambio | 403 de rol o 404 de recurso ajeno | Cada cuenta ve solo su departamento |
| Esperar 10 segundos desde apertura | Servo baja localmente | Próxima consulta reporta cerrada | Muestra cerrada cuando llega el reporte |
| Llavero digital | Abre | Evento autenticado y orden confirmada | Historial y estado se actualizan |
| Solicitud de revisión denegada | Rojo, sin apertura | Intento denegado y orden de indicador | Historial refleja la decisión |
| Revisión sin respuesta durante 30 s | Sin movimiento | El dashboard calcula estado vencido | Desaparecen los botones para decidir |
| Repetir un POST con el mismo UUID | Un solo movimiento | Mismo evento y una orden | Una fila por solicitud |
| Perder Wi‑Fi con barrera abierta | Cierra localmente y rechaza nuevas lecturas | Sin confirmación durante la caída, órdenes expiran | Placa desconectada tras 8 s |
| Recuperar Wi‑Fi | Publica posición vigente y acepta una lectura nueva | Heartbeat y órdenes nuevas | Placa conectada y estado recuperado |

Las comprobaciones de voltaje, calibración, cierre físico de 10 segundos, comportamiento de la radio y uso en smartphone necesitan la maqueta conectada. Para el cierre, cronometren desde que se da la señal de apertura y prueben también cortando el Wi‑Fi sin cortar alimentación.

Para repetir la prueba de la API, creen una base MySQL vacía y configuren `TEST_DB_URL` (por ejemplo, `jdbc:mysql://127.0.0.1:3306/arduinillo_test`), `TEST_DB_USER` y `TEST_DB_PASSWORD` en PowerShell. Ejecuten `.\gradlew.bat :backend:test --rerun-tasks`. La prueba inserta datos ficticios, simula llamadas de la placa y comprueba permisos, revocación, confirmaciones e idempotencia. Cada ejecución requiere una base de verificación nueva y distinta de la base de la maqueta.

## 10. Guion de demostración en dupla

| Responsable | Demostración | Rúbrica |
|---|---|---|
| Estudiante 1 | Presenta alimentación, RC522, servo, aro y pines NodeMCU. Lee un UID real. | Prototipo · 25 |
| Estudiante 2 | Muestra EC2, MySQL y la relación entre cuenta, UID, evento y orden. Explica HTTPS y separación por roles. | Diseño técnico · 25 |
| Estudiante 1 | Presenta el llavero activo, mide cierre local, bloquea o usa uno perdido y repite la lectura. | Funcionalidad · 30 |
| Estudiante 2 | En el teléfono, entra como administrador, agrega/modifica/elimina un operador, registra una credencial, cambia su estado y muestra historial. Prueba control manual, revisión y llavero digital como operador. | App móvil · 50 |

En la maqueta se confirma la señal de posición y se valida un UID para demostrar la integración. Una instalación real requeriría una credencial con autenticación criptográfica, sensores de posición y obstrucción, y mecanismos de operación local para contingencias.
