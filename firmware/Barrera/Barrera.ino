#include <ArduinoJson.h>
#include <Adafruit_NeoPixel.h>
#include <ESP8266HTTPClient.h>
#include <ESP8266WiFi.h>
#include <MFRC522.h>
#include <Servo.h>
#include <SPI.h>
#include <Ticker.h>
#include <WiFiClientSecureBearSSL.h>
#include <time.h>

#include "BarreraSecrets.h"

constexpr uint8_t LED_COUNT = 16;  // Pauta: 12. Usar 16 con aprobación docente.
constexpr uint8_t PIN_SERVO = D1;
constexpr uint8_t PIN_RING = D2;
constexpr uint8_t PIN_SELECT = D0;
constexpr int CLOSED_US = 1000;  // Calibrar con el brazo liviano.
constexpr int OPEN_US = 1550;
constexpr uint32_t OPEN_MS = 10000;
constexpr uint32_t POLL_MS = 1200;
constexpr uint32_t CARD_POLL_MS = 120;
constexpr uint32_t CARD_ABSENT_MS = 350;
constexpr uint32_t RECONNECT_MS = 15000;

MFRC522 reader(PIN_SELECT, MFRC522::UNUSED_PIN);
Servo servo;
Adafruit_NeoPixel ring(LED_COUNT, PIN_RING, NEO_GRB + NEO_KHZ800);
Ticker localTimer;
BearSSL::X509List rootCa(API_ROOT_CA);

volatile bool isOpen = false;
volatile uint32_t openedAt = 0;
uint32_t lastPoll = 0;
uint32_t lastCardPoll = 0;
uint32_t lastCardSeen = 0;
uint32_t lastReconnect = 0;
uint32_t redAt = 0;
bool showingRed = false;

String presentUid;
String unsentUid;
String scanId;
String pendingAck;
String lastAppliedId;

void checkAutoClose() {
  if (isOpen && uint32_t(millis() - openedAt) >= OPEN_MS) {
    servo.writeMicroseconds(CLOSED_US);
    isOpen = false;
  }
}

void closeBarrier() {
  if (isOpen) {
    servo.writeMicroseconds(CLOSED_US);
    isOpen = false;
  }
  showingRed = false;
}

void openBarrier() {
  if (!isOpen) {
    openedAt = millis();
    servo.writeMicroseconds(OPEN_US);
    isOpen = true;
  }
  showingRed = false;
}

void indicateDenial() {
  showingRed = true;
  redAt = millis();
}

void updateRing() {
  static uint32_t currentColor = UINT32_MAX;
  if (showingRed && uint32_t(millis() - redAt) >= 1800) {
    showingRed = false;
  }
  const uint32_t next = showingRed ? ring.Color(255, 0, 0)
                        : isOpen ? ring.Color(0, 255, 0) : 0;
  if (next != currentColor) {
    currentColor = next;
    ring.fill(next);
    ring.show();
  }
}

String newScanId() {
  uint8_t bytes[16];
  for (uint8_t offset = 0; offset < sizeof(bytes); offset += 4) {
    const uint32_t value = ESP.random();
    memcpy(bytes + offset, &value, sizeof(value));
  }
  bytes[6] = (bytes[6] & 0x0F) | 0x40;
  bytes[8] = (bytes[8] & 0x3F) | 0x80;
  constexpr char hex[] = "0123456789abcdef";
  char value[37];
  uint8_t cursor = 0;
  for (uint8_t index = 0; index < sizeof(bytes); ++index) {
    if (index == 4 || index == 6 || index == 8 || index == 10) value[cursor++] = '-';
    value[cursor++] = hex[bytes[index] >> 4];
    value[cursor++] = hex[bytes[index] & 0x0F];
  }
  value[cursor] = '\0';
  return String(value);
}

bool networkReady() {
  return WiFi.status() == WL_CONNECTED && time(nullptr) >= 1700000000;
}

void scanCard() {
  const uint32_t now = millis();
  if (uint32_t(now - lastCardPoll) < CARD_POLL_MS) return;
  lastCardPoll = now;

  byte answer[2];
  byte length = sizeof(answer);
  const auto status = reader.PICC_WakeupA(answer, &length);
  if (status == MFRC522::STATUS_TIMEOUT && uint32_t(now - lastCardSeen) >= CARD_ABSENT_MS) {
    presentUid = "";
    return;
  }
  if (status != MFRC522::STATUS_OK && status != MFRC522::STATUS_COLLISION) return;
  lastCardSeen = now;
  if (!reader.PICC_ReadCardSerial()) return;

  constexpr char hex[] = "0123456789ABCDEF";
  char uid[21];
  for (byte index = 0; index < reader.uid.size; ++index) {
    const byte value = reader.uid.uidByte[index];
    uid[2 * index] = hex[value >> 4];
    uid[2 * index + 1] = hex[value & 0x0F];
  }
  uid[2 * reader.uid.size] = '\0';
  reader.PICC_HaltA();
  if (presentUid == uid) return;
  presentUid = uid;
  Serial.printf("UID: %s\n", uid);
  if (!networkReady()) {
    Serial.println("Validación no disponible. Retira y vuelve a acercar el llavero.");
    indicateDenial();
    return;
  }
  unsentUid = uid;
  scanId = newScanId();
}

bool exchange(JsonDocument &reply, bool includeScan) {
  BearSSL::WiFiClientSecure tls;
  tls.setTrustAnchors(&rootCa);
  tls.setSSLVersion(BR_TLS12, BR_TLS12);

  HTTPClient http;
  http.setTimeout(1600);
  if (!http.begin(tls, String(API_BASE) + "/api/device/sync")) return false;
  http.addHeader("Authorization", String("Device ") + DEVICE_KEY);
  http.addHeader("Content-Type", "application/json");
  http.useHTTP10(true);

  JsonDocument request;
  request["reader_id"] = READER_ID;
  request["position"] = isOpen ? "ABIERTA" : "CERRADA";
  if (pendingAck.length()) request["ack_id"] = pendingAck;
  if (includeScan) {
    request["uid"] = unsentUid;
    request["scan_id"] = scanId;
  }

  String body;
  serializeJson(request, body);
  const int status = http.POST(body);
  bool ok = false;
  if (status == 200 && http.getSize() <= 1024) {
    const String response = http.getString();
    ok = response.length() <= 1024 && !deserializeJson(reply, response) && reply.is<JsonObject>();
  }
  if (!ok) Serial.printf("No se pudo sincronizar. HTTP %d\n", status);
  http.end();
  return ok;
}

void receiveOrder(JsonObjectConst order) {
  if (order.isNull()) return;
  const char *id = order["id"] | "";
  const char *position = order["position"] | "";
  const uint64_t expiresAt = order["expires_at"] | uint64_t(0);
  const uint64_t latestCurrentTime = uint64_t(time(nullptr)) * 1000 + 999;
  if (strlen(id) != 36 || expiresAt <= latestCurrentTime) return;

  if (lastAppliedId != id) {
    if (!strcmp(position, "ABIERTA")) openBarrier();
    else if (!strcmp(position, "CERRADA")) closeBarrier();
    else if (!strcmp(position, "DENEGAR")) indicateDenial();
    else return;
    lastAppliedId = id;
    Serial.printf("Orden %s aplicada: %s\n", id, position);
  }
  pendingAck = id;
}

void synchronize() {
  const uint32_t now = millis();
  const bool hasScan = unsentUid.length() != 0;
  if (!hasScan && uint32_t(now - lastPoll) < POLL_MS) return;
  lastPoll = now;
  if (!networkReady()) {
    if (hasScan) {
      indicateDenial();
      unsentUid = "";
    }
    if (WiFi.status() != WL_CONNECTED && uint32_t(now - lastReconnect) >= RECONNECT_MS) {
      lastReconnect = now;
      WiFi.reconnect();
    }
    return;
  }

  JsonDocument reply;
  const bool ok = exchange(reply, hasScan);
  checkAutoClose();
  unsentUid = "";
  if (!ok) {
    if (hasScan) indicateDenial();
    return;
  }
  if (pendingAck.length() && pendingAck == (reply["ack_id"] | "")) pendingAck = "";
  if (hasScan && strcmp(reply["scan_result"] | "", "PERMITIDO") != 0) indicateDenial();
  if (uint32_t(millis() - now) <= 4500) receiveOrder(reply["order"].as<JsonObjectConst>());
}

void setup() {
  Serial.begin(115200);
  servo.attach(PIN_SERVO, 800, 2200, CLOSED_US);
  localTimer.attach_ms(25, checkAutoClose);
  ring.begin();
  ring.setBrightness(45);
  ring.clear();
  ring.show();
  SPI.begin();
  reader.PCD_Init();
  reader.PCD_DumpVersionToSerial();
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  configTime(0, 0, "pool.ntp.org", "time.google.com");
}

void loop() {
  updateRing();
  scanCard();
  synchronize();
  updateRing();
  yield();
}
