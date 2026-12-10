/*
 * Romberg balance capture — ESP32 + MPU6050
 *
 * Pins: SDA=21, SCL=22, buzzer=25
 * Rate: 50 Hz for 30 s
 *
 * Serial Monitor commands:
 *   baseline  eyes-open reference capture for a live test
 *   test      capture to classify; the web UI offers to predict pass/fail
 *   1 / 0     plain labeled eyes-open / eyes-closed capture for training
 * After each capture, builds CSV (ax,ay,az,gx,gy,gz) and POSTs it to Spring,
 * which stores it in Neon:
 *   POST {API_BASE}/api/tests?phase=baseline|test  or  ?eyesOpen=1|0
 * Captures with fewer than 1500 samples are not used for training or predictions.
 *
 * Edit WIFI_* and API_BASE before flashing.
 * API_BASE must be your computer's LAN IP (not localhost), e.g.:
 *   http://192.168.1.20:8080
 */

#include <WiFi.h>
#include <Wire.h>
#include <Adafruit_MPU6050.h>
#include <Adafruit_Sensor.h>

// ---- edit these before flashing ----
const char *WIFI_SSID = "YOUR_WIFI_SSID";
const char *WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";
const char *API_BASE = "http://192.168.1.20:8080"; // Mac LAN IP + Spring port
// ------------------------------------

Adafruit_MPU6050 mpu;

#define SDA_PIN 21
#define SCL_PIN 22
#define BUZZER_PIN 25

const unsigned long TEST_DURATION = 30000;
const unsigned long SAMPLE_INTERVAL = 20; // 50 Hz
const int MIN_SAMPLES = 1500;

void beep(unsigned int count = 1) {
  for (unsigned int i = 0; i < count; i++) {
    digitalWrite(BUZZER_PIN, HIGH);
    delay(150);
    digitalWrite(BUZZER_PIN, LOW);
    if (i + 1 < count) {
      delay(100);
    }
  }
}

void connectWifi() {
  Serial.print("Connecting to WiFi ");
  Serial.println(WIFI_SSID);
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  unsigned long start = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - start < 20000) {
    delay(400);
    Serial.print(".");
  }
  Serial.println();

  if (WiFi.status() == WL_CONNECTED) {
    Serial.print("WiFi OK. IP: ");
    Serial.println(WiFi.localIP());
  } else {
    Serial.println("WiFi failed — tests will still run but POST will fail.");
  }
}

// HTTPClient::POST(String) sends Content-Length but drops a ~65KB body (server sees 0 bytes).
// Write the CSV ourselves in 1KB chunks.
// phase is "baseline", "test", or "" for a plain capture labeled by eyesOpen.
// Returns the HTTP status code, or -1 if the request never got a response.
int postCsvToApi(const String &csvContent, int sampleCount, int eyesOpen, const String &phase) {
  if (WiFi.status() != WL_CONNECTED) {
    Serial.println("POST skipped: WiFi not connected");
    return -1;
  }

  String base = API_BASE;
  if (base.startsWith("http://")) {
    base = base.substring(7);
  }
  int colon = base.indexOf(':');
  String host = colon > 0 ? base.substring(0, colon) : base;
  uint16_t port = colon > 0 ? (uint16_t)base.substring(colon + 1).toInt() : 80;
  if (port == 0) {
    port = 80;
  }

  String path = "/api/tests?durationMs=30000&sampleCount=" + String(sampleCount);
  if (phase.length() > 0) {
    path += "&phase=" + phase;
  } else {
    path += "&eyesOpen=" + String(eyesOpen);
  }

  Serial.print("POSTing CSV to http://");
  Serial.print(host);
  Serial.print(":");
  Serial.print(port);
  Serial.println(path);
  Serial.print("csvBytes=");
  Serial.println(csvContent.length());

  WiFiClient client;
  client.setTimeout(20000);
  if (!client.connect(host.c_str(), port)) {
    Serial.println("TCP connect failed");
    return -1;
  }

  String header;
  header.reserve(200);
  header += "POST ";
  header += path;
  header += " HTTP/1.1\r\nHost: ";
  header += host;
  header += "\r\nContent-Type: text/csv\r\nContent-Length: ";
  header += String(csvContent.length());
  header += "\r\nConnection: close\r\n\r\n";

  if (client.print(header) != (int)header.length()) {
    Serial.println("Header send failed");
    client.stop();
    return -1;
  }

  const uint8_t *data = (const uint8_t *)csvContent.c_str();
  size_t offset = 0;
  size_t total = csvContent.length();
  unsigned long lastProgress = millis();
  while (offset < total) {
    size_t chunk = total - offset;
    if (chunk > 1024) {
      chunk = 1024;
    }
    size_t wrote = client.write(data + offset, chunk);
    if (wrote == 0) {
      // WiFi send buffer is full; brief stalls are normal on a busy network
      if (!client.connected() || millis() - lastProgress > 20000) {
        Serial.println("Body send stalled");
        client.stop();
        return -1;
      }
      delay(50);
      continue;
    }
    offset += wrote;
    lastProgress = millis();
  }
  client.flush();
  Serial.print("csvBytesSent=");
  Serial.println(offset);

  String statusLine = client.readStringUntil('\n');
  statusLine.trim();
  Serial.println(statusLine);
  int code = -1;
  int space = statusLine.indexOf(' ');
  if (space > 0) {
    code = statusLine.substring(space + 1).toInt();
  }

  String response;
  unsigned long waitStart = millis();
  while (client.connected() && millis() - waitStart < 8000) {
    while (client.available()) {
      char c = client.read();
      if (response.length() < 400) {
        response += c;
      }
      waitStart = millis();
    }
    delay(10);
  }
  client.stop();

  int bodyStart = response.indexOf("\r\n\r\n");
  if (bodyStart >= 0) {
    Serial.println(response.substring(bodyStart + 4));
  }

  return code;
}

void runRombergTest(int eyesOpen, const String &phase) {
  Serial.println("ROMBERG_TEST_START");
  if (phase.length() > 0) {
    Serial.print("phase=");
    Serial.println(phase);
  } else {
    Serial.print("eyesOpen=");
    Serial.println(eyesOpen);
  }
  beep(1);

  String csv = "ax,ay,az,gx,gy,gz\n";
  int sampleCount = 0;

  unsigned long startTime = millis();
  unsigned long nextSample = startTime;

  while (millis() - startTime < TEST_DURATION) {
    unsigned long now = millis();

    if ((long)(now - nextSample) >= 0) {
      if ((long)(now - nextSample) >= (long)SAMPLE_INTERVAL) {
        nextSample = now;
      }

      sensors_event_t a, g, temp;
      mpu.getEvent(&a, &g, &temp);

      // Serial debug still includes time_ms; stored CSV does not
      Serial.print(now - startTime);
      Serial.print(",");
      Serial.print(a.acceleration.x, 4);
      Serial.print(",");
      Serial.print(a.acceleration.y, 4);
      Serial.print(",");
      Serial.print(a.acceleration.z, 4);
      Serial.print(",");
      Serial.print(g.gyro.x, 4);
      Serial.print(",");
      Serial.print(g.gyro.y, 4);
      Serial.print(",");
      Serial.println(g.gyro.z, 4);

      char line[96];
      snprintf(
          line,
          sizeof(line),
          "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f\n",
          a.acceleration.x,
          a.acceleration.y,
          a.acceleration.z,
          g.gyro.x,
          g.gyro.y,
          g.gyro.z);
      csv += line;
      sampleCount++;

      nextSample += SAMPLE_INTERVAL;
    }
  }

  Serial.println("ROMBERG_TEST_END");
  Serial.print("Samples: ");
  Serial.println(sampleCount);
  if (sampleCount < MIN_SAMPLES) {
    Serial.print("WARNING: fewer than ");
    Serial.print(MIN_SAMPLES);
    Serial.println(" samples; this capture will not be used for training or predictions.");
  }

  int code = -1;
  int attempt = 0;
  // Retry network and server errors; a 4xx means Spring rejected the capture, so retrying won't help.
  while (code < 0 || code >= 500) {
    attempt++;
    if (attempt > 1) {
      Serial.print("Retrying upload, attempt ");
      Serial.println(attempt);
      delay(2000);
    }
    code = postCsvToApi(csv, sampleCount, eyesOpen, phase);
  }
  if (code >= 200 && code < 300) {
    if (phase == "baseline") {
      Serial.println("Baseline uploaded. Type test for the capture to classify.");
    } else if (phase == "test") {
      Serial.println("Test uploaded. Press Yes in the web UI to predict pass/fail.");
    } else {
      Serial.println("CSV uploaded to Neon.");
    }
    beep(2);
  } else {
    Serial.print("Upload rejected (HTTP ");
    Serial.print(code);
    Serial.println("). If this was a test, send baseline first.");
    beep(3);
  }
}

void setup() {
  Serial.begin(115200);

  pinMode(BUZZER_PIN, OUTPUT);
  digitalWrite(BUZZER_PIN, LOW);

  Wire.begin(SDA_PIN, SCL_PIN);

  if (!mpu.begin()) {
    Serial.println("MPU6050 not detected!");
    while (true) {
      delay(100);
    }
  }

  mpu.setAccelerometerRange(MPU6050_RANGE_2_G);
  mpu.setGyroRange(MPU6050_RANGE_250_DEG);
  mpu.setFilterBandwidth(MPU6050_BAND_21_HZ);

  connectWifi();

  Serial.println("BUILD live-baseline-test");
  Serial.println("MPU6050 ready.");
  printCommands();
}

void printCommands() {
  Serial.println("Type baseline (eyes-open reference) or test (capture to classify).");
  Serial.println("Or send 1 (eyes open) / 0 (eyes closed) for a plain training capture.");
}

void loop() {
  if (Serial.available() > 0) {
    // Works with any Serial Monitor line ending; with "No line ending" it returns after the 1 s timeout.
    String command = Serial.readStringUntil('\n');
    command.trim();
    command.toLowerCase();

    if (command == "baseline") {
      runRombergTest(1, "baseline");
    } else if (command == "test") {
      runRombergTest(0, "test");
    } else if (command == "1" || command == "0") {
      runRombergTest(command.toInt(), "");
    } else {
      Serial.print("Ignored \"");
      Serial.print(command);
      Serial.println("\".");
      printCommands();
    }
  }
}
