# Kenshi per Android (fork personale di Winlator)

Fork di [Winlator](https://github.com/brunodev85/winlator) 11.2 (LGPL-2.1) che fa **una sola cosa**: avviare
Kenshi su un Pixel 9 (Tensor G4, GPU Mali-G715), con impostazioni già calibrate e un overlay touch
pensato per un gioco di tipo RTS. Il gioco **non è incluso**: all'avvio scegli la cartella dove hai copiato
la tua installazione di Kenshi.

- Nome app: **Kenshi** · pacchetto: `it.forgotten` (si installa accanto a Winlator, non lo sostituisce)
- Uso personale

## Installazione

1. Copia la cartella di Kenshi (quella con `kenshi_x64.exe`) nel telefono, ad es. `/storage/emulated/0/Games/Kenshi`.
   Consigliata la versione **GOG** (senza DRM): la versione Steam di solito richiede il client Steam in esecuzione.
2. Installa `Kenshi.apk`, apri l'app e concedi il permesso di accesso alla memoria.
3. Attendi l'installazione dei file di sistema (Wine + Box64, solo al primo avvio).
4. **Scegli cartella** → seleziona la cartella di Kenshi (oppure **Percorso manuale**).
5. Se nella cartella c'è un launcher separato e vuoi usarlo, premi **Avvia un altro .exe della cartella** e sceglilo dall'elenco. Se non c'è, va bene così: le opzioni si impostano dentro il gioco.
6. Premi **GIOCA**.

## Cosa fa per ridurre il lag

| Area | Impostazione | Perché |
|---|---|---|
| GPU | DXVK + **Vortek** (auto) | Il Pixel 9 ha una GPU Mali: Turnip (driver Adreno) non funziona, Vortek porta Vulkan al driver Mali. DXVK 2.4.1 se Vulkan ≥ 1.3, altrimenti 1.10.3 |
| CPU | Affinità sui **core big** | Kenshi viene fissato su cpu4-7 (Cortex-X4 + 3× A720) e lascia i 4 A520 lenti a Wine/Android. Rilevamento automatico via `cpuinfo_max_freq` |
| Box64 | Preset **Performance** + **DynaCache** | Traduzione x86→ARM aggressiva. DynaCache salva su disco il codice tradotto: meno stuttering dal secondo avvio |
| Frame | **Limite 30 FPS** (DXVK) + VSync off | Il Tensor G4 va in throttling termico in fretta: 30 FPS stabili sono meglio di 45 che crollano a 15 |
| Wine | Avvio servizi "aggressivo", esync, niente debug | Meno processi in background |
| Componenti | d3dx/d3dcompiler nativi, vcrun2010; niente directmusic/wmdecoder | Solo ciò che serve a Kenshi |
| kenshi.cfg | Risoluzione = desktop virtuale, Full Screen=Yes, VSync=No | Solo chiavi già esistenti; backup in `kenshi.cfg.forgotten.bak` |

Tutto è modificabile dal launcher (renderer, versione DXVK, FPS, preset Box64, audio, HUD, variabili extra).
Se Kenshi crasha all'avvio prova nell'ordine: Box64 → *Intermedio* / *Stabilità*, DynaCache off, DXVK 1.10.3,
renderer *WineD3D + Gladio*.

Consigli in gioco: ombre basse o spente, erba e distanza visiva al minimo, poche unità sullo schermo.
Kenshi è molto pesante sulla CPU (simulazione del mondo): aspettati un gioco giocabile a bassa risoluzione,
non fluido come su PC.

## Perché al primo GIOCA compare "Preparazione dei file di gioco"

Android non permette di eseguire codice (DLL/EXE) dalla memoria condivisa (`/storage/emulated/0`):
Wine non riuscirebbe a caricare le DLL di Kenshi e il gioco si chiuderebbe subito. Per questo l'app crea
una copia "ombra" in memoria interna: copia solo `.exe`/`.dll` (poche centinaia di MB), mentre dati,
salvataggi e mod restano nella tua cartella e sono solo collegati. Dal secondo avvio la copia è
incrementale (solo i file cambiati).

**Caricamenti:** ogni accesso alla memoria condivisa passa dal filtro FUSE di Android, e Wine per ogni file
aperto rilegge la cartella (ricerca senza maiuscole/minuscole): con le decine di migliaia di file di Kenshi
il caricamento diventa lentissimo. Per questo, al primo GIOCA l'app propone di copiare anche la cartella
`data` (gli asset del gioco) in memoria interna: la copia si fa una volta sola, i salvataggi (`save`) e i
file di configurazione restano nella tua cartella. Si disattiva da *Prestazioni → Copia i dati di gioco*
(lo spazio viene liberato) e si riallinea da *Manutenzione* dopo un aggiornamento del gioco.

Nella copia ombra viene aggiunto anche il runtime **MFC di Visual C++ 2010** (`mfc100u.dll` ecc., dal
redistributable ufficiale Microsoft x64 SP1): `kenshi_x64.exe` lo richiede ma il componente `vcrun2010` di
Winlator non lo contiene, e senza di esso Wine chiude il gioco dopo pochi secondi
(`mfc100u.dll not found`, status `c0000135`). La tua cartella di Kenshi non viene modificata.

## Overlay touch

| Comando | Azione |
|---|---|
| Joystick sinistro | Telecamera (W/A/S/D) |
| ⟲ Q / E ⟳ | Ruota la telecamera |
| Tocco | Click sinistro (seleziona) |
| Trascina | Selezione a riquadro (click sinistro trascinato) |
| Tocco prolungato | Click destro (muovi / attacca / interagisci) |
| SEL / ORD | In ORD il tocco è un click destro e il trascinamento ruota la telecamera |
| Due dita | Pizzica = zoom (rotellina) · trascina = ruota telecamera (tasto centrale) |
| PAUSA ▶ ▶▶ ▶▶▶ | Spazio, F2, F3, F4 (velocità di gioco) |
| ZOOM+ / ZOOM− | Rotellina (si ripete tenendo premuto) |
| SHIFT / CTRL | Restano premuti finché non li tocchi di nuovo (ordini in coda, ecc.) |
| ALT | Evidenzia oggetti |
| 1–5, TUTTI, TAB | Seleziona personaggio, tutta la squadra (`), cambia squadra |
| INV PERS MAPPA TECH CRAFT COSTR | I, C, M, T, Y, B |
| SALVA / CARICA | F5 / F9 · UI = F7 (nasconde interfaccia) · ESC |
| ☰ ⌨ ◱ | Menu Winlator, tastiera Android, nascondi overlay (resta il touchpad classico) |

I tasti seguono i binding predefiniti di Kenshi: se li hai cambiati nel gioco, rimettili di default.

## Compilare

Requisiti: JDK 17+, Android SDK 35, NDK 24.0.8215888, CMake 3.22.1.

```bash
echo "sdk.dir=/percorso/android-sdk" > local.properties
./gradlew assembleRelease
```

L'APK firmato (chiave personale in `keystore/`, password `forgotten`) è in `app/build/outputs/apk/release/`.

### Perché `it.forgotten` e cos'è `tools/patch_package_paths.py`

Il rootfs di Winlator (glibc, Wine, Box64, Mesa) ha il percorso `/data/data/com.winlator/...` compilato
dentro i binari. Per avere un'app separata, il nome del pacchetto deve avere **la stessa lunghezza**
(12 caratteri): `it.forgotten`. Lo script riscrive quei percorsi in tutti gli archivi `.tzst` degli asset
(già fatto in questo repository). Va rieseguito solo se aggiorni gli asset da Winlator:

```bash
pip install zstandard
python3 tools/patch_package_paths.py app/src/main it.forgotten
python3 tools/patch_package_paths.py app/src/main com.winlator --check   # deve dare "total 0"
```

I componenti scaricabili da internet di Winlator (altre versioni di Box64/DXVK/Turnip) non sono esposti
nell'interfaccia perché non sarebbero patchati.

## File principali del fork

- `app/src/main/java/com/winlator/kenshi/KenshiActivity.java` – nuova interfaccia (unica schermata)
- `.../kenshi/KenshiSetup.java` – container Wine dedicato, renderer, env, core big, drive `K:` = cartella Kenshi
- `.../kenshi/KenshiCfg.java` – adattamento di `kenshi.cfg`
- `.../kenshi/KenshiTouchOverlay.java` – overlay touch
- `XServerDisplayActivity.java` – modalità Kenshi (overlay, menu ridotto, affinità CPU, ritorno al launcher)
