// Prueba BLE para el Guante Traductor
// La ESP32 se anuncia como "GuanteSenas" y manda palabras al celular cada pocos segundos.
// Usa los mismos UUID que GloveConfig.kt en la app. Si cambias uno, cámbialo en los dos lados.
//
// Placa: ESP32 (paquete "esp32" de Espressif en el Gestor de tarjetas del Arduino IDE)

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

#define DEVICE_NAME  "GuanteSenas"
#define SERVICE_UUID "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_UUID    "beb5483e-36e1-4688-b7f5-ea07361b26a8"

BLEServer* pServer = nullptr;
BLECharacteristic* pChar = nullptr;
bool connected = false;

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* s) {
    connected = true;
    Serial.println("Celular conectado");
  }
  void onDisconnect(BLEServer* s) {
    connected = false;
    Serial.println("Celular desconectado, anunciando de nuevo...");
    BLEDevice::startAdvertising();
  }
};

// Manda un mensaje. Termina con \n para que la app sepa dónde acaba.
void sendMsg(const char* msg) {
  if (!connected) return;
  pChar->setValue((uint8_t*)msg, strlen(msg));
  pChar->notify();
  Serial.print("Enviado: ");
  Serial.print(msg);
}

// Secuencia de prueba:
//  - HOLA y GRACIAS: palabras completas, se dicen al instante
//  - H, O, L, A + SPACE: letras sueltas que se acumulan y se dicen con SPACE
//  - CORRECT + ADIOS: corrección ("perdón, quise decir adiós")
//  - BAT:85: nivel de pila del guante
const char* secuencia[] = {
  "HOLA\n",
  "GRACIAS\n",
  "H\n", "O\n", "L\n", "A\n", "SPACE\n",
  "CORRECT\n", "ADIOS\n",
  "BAT:85\n"
};
const int total = sizeof(secuencia) / sizeof(secuencia[0]);
int indice = 0;
unsigned long ultimo = 0;

void setup() {
  Serial.begin(115200);

  BLEDevice::init(DEVICE_NAME);
  pServer = BLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());

  BLEService* service = pServer->createService(SERVICE_UUID);
  pChar = service->createCharacteristic(
    CHAR_UUID,
    BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY
  );
  pChar->addDescriptor(new BLE2902());   // permite activar notificaciones
  service->start();

  BLEAdvertising* adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.println("Anunciando como GuanteSenas. Abre la app y toca Iniciar guante.");
}

void loop() {
  if (connected && millis() - ultimo > 2500) {
    ultimo = millis();
    sendMsg(secuencia[indice]);
    indice = (indice + 1) % total;
  }
  delay(20);
}
