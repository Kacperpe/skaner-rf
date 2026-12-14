# Skaner RF

Pasywny skaner Wi-Fi i Bluetooth LE na Androida 11+.

## Instalacja
Zakładka **Releases** → `latest` → `SkanerRF.apk`. Każdy push na `main` buduje nową wersję, która instaluje się jako aktualizacja.

## Funkcje
1. **Producenci offline** – baza OUI (Wireshark) i Bluetooth company ID (Nordic), pobierane przy buildzie.
2. **Wykrywanie trackerów** – AirTag/Find My, SmartTag, Tile, Chipolo, Google Find My Device; alert, gdy tracker jest z Tobą ≥10 min i w miejscach oddalonych o ≥300 m.
3. **Namierzanie** – kliknij urządzenie: duży RSSI, wykres z 2 minut, orientacyjna odległość, dźwięk jak licznik Geigera.
4. **Analizator kanałów** – wykres zajętości 2,4/5/6 GHz i najlepszy kanał dla routera.
5. **Szczegóły sieci** – standard Wi-Fi, szerokość kanału, WPA2/WPA3, WPS i krótki audyt.
6. **Dekodowanie BLE + GATT** – iBeacon, Eddystone, Apple Continuity; połączenie i odczyt usług (bateria, producent, firmware…).
7. **Historia** – baza SQLite: sesje, znane urządzenia, oznaczenie 🆕 dla nowych.
8. **Mapa** (OpenStreetMap) i eksport **WiGLE CSV**.
9. **ESP32** – firmware w `esp32-sniffer/` (probe requesty, klienci sieci), łączy się z apką przez BLE. Gotowe `.bin` w Actions → „Build ESP32 firmware” → Artifacts.
10. **Ruch DNS aplikacji** – lokalny VPN przechwytuje tylko DNS: która apka łączy się z jaką domeną, eksport `.pcap` do Wiresharka. Wyłącz „Prywatny DNS” w Androidzie i „Bezpieczny DNS” w Chrome.

## Szybsze skanowanie Wi-Fi
**Opcje programisty → Ograniczanie skanowania Wi-Fi → wyłącz.** Pasek statusu pokazuje, czy skany są odrzucane.

## Lista obserwowanych
| Reguła | Znaczenie |
|---|---|
| `AA:BB:CC` | początek adresu MAC |
| `cid:0x004C` | BLE company ID |
| `name:tekst` / `tekst` | fragment nazwy, SSID albo producenta |

## Uwagi
- W Polsce art. 66 ust. 4 pkt 4 Prawa o ruchu drogowym zakazuje wyposażania pojazdu w urządzenia informujące o działaniu sprzętu kontrolno-pomiarowego – nie używaj apki w ten sposób podczas jazdy.
- Przechwytuj tylko własny ruch i sieci, do których masz prawo.
