// Serial-only marker for verifying an application-only update on this ESP32.
void setup() {
  Serial.begin(115200);
}

void loop() {
  static unsigned long count = 0;
  Serial.printf("SX32-OK %lu\n", count++);
  delay(250);
}
