# Skaner RF

Pasywny skaner Wi-Fi i Bluetooth LE na Androida (11+) z listą obserwowanych identyfikatorów i eksportem do CSV.

## Instalacja
Najnowszy APK: zakładka **Releases** → `latest` → `SkanerRF.apk`. Każdy push na `main` buduje nową wersję (GitHub Actions); kolejne wersje instalują się jako aktualizacja.

## Szybsze skanowanie Wi-Fi
Android domyślnie pozwala na 4 skany Wi-Fi na 2 minuty. Wyłącz: **Opcje programisty → Ograniczanie skanowania Wi-Fi**. Pasek statusu w apce pokaże, czy skany są odrzucane. BLE nie ma tego limitu.

## Lista obserwowanych
Jedna reguła na linię:

| Reguła | Znaczenie |
|---|---|
| `AA:BB:CC` | początek adresu MAC (OUI producenta) |
| `cid:0x004C` | BLE company ID z danych producenta |
| `name:tekst` lub `tekst` | fragment nazwy BLE / SSID |
| `# ...` | komentarz |

Pasujące urządzenia są podświetlone i na górze listy.

## Uwagi
- Urządzenia z **losowym MAC** (oznaczone w liście) mają bezużyteczne OUI – dopasowuj je po nazwie albo company ID.
- Eksport CSV trafia do folderu Pobrane; zawiera pozycję GPS z momentu najsilniejszego sygnału.
- W Polsce art. 66 ust. 4 pkt 4 Prawa o ruchu drogowym zakazuje wyposażania pojazdu w urządzenia informujące o działaniu sprzętu kontrolno-pomiarowego – nie używaj apki w ten sposób podczas jazdy.
