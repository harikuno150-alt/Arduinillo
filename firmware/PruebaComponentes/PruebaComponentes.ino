#include <Adafruit_NeoPixel.h>
#include <MFRC522.h>
#include <Servo.h>
#include <SPI.h>

constexpr uint8_t LED_COUNT = 16;
constexpr int CLOSED_US = 1000;
constexpr int OPEN_US = 1550;
MFRC522 reader(D0, MFRC522::UNUSED_PIN);
Servo servo;
Adafruit_NeoPixel ring(LED_COUNT, D2, NEO_GRB + NEO_KHZ800);
char mode = 0;

void setup() {
  Serial.begin(115200);
  SPI.begin();
  reader.PCD_Init();
  reader.PCD_DumpVersionToSerial();
  ring.begin();
  ring.setBrightness(45);
  ring.clear();
  ring.show();
  Serial.println("r = leer RFID | a = subir servo | c = bajar servo | v = verde | x = rojo | o = apagar aro");
}

void loop() {
  if (Serial.available()) {
    const char input = Serial.read();
    if (input == 'a' || input == 'c') {
      const int target = input == 'a' ? OPEN_US : CLOSED_US;
      if (!servo.attached()) servo.attach(D1, 800, 2200, target);
      else servo.writeMicroseconds(target);
    } else if (input == 'v' || input == 'x' || input == 'o') {
      ring.fill(input == 'v' ? ring.Color(0, 255, 0) :
                input == 'x' ? ring.Color(255, 0, 0) : 0);
      ring.show();
    } else if (input == 'r') {
      mode = 'r';
      Serial.println("Acerca la tarjeta o el llavero al RC522.");
    }
  }

  if (mode == 'r' && reader.PICC_IsNewCardPresent() && reader.PICC_ReadCardSerial()) {
    Serial.print("UID: ");
    for (byte index = 0; index < reader.uid.size; ++index) {
      Serial.printf("%02X", reader.uid.uidByte[index]);
    }
    Serial.println();
    reader.PICC_HaltA();
  }
  yield();
}
