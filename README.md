# YT Skip – automatické ťuknutie na „Preskočiť reklamu“ (Android)

Malá Android appka (služba prístupnosti), ktorá v aplikácii **YouTube** (a YouTube Music)
čaká, kým sa vpravo dole vo videu objaví tlačidlo **„Preskočiť“ / „Skip“**, a hneď naň ťukne
za vás. Reklamu **neblokuje**: kým YouTube tlačidlo nezobrazí, nič sa nedeje, takže tú časť
reklamy, ktorú treba pozrieť, uvidíte ako doteraz. Ide len o to, aby ste nemuseli
chodiť k telefónu/TV a ťukať.

## Inštalácia

1. Na telefóne stiahnite APK:
   **[apk/YT-Skip.apk](https://github.com/gstaron/yt-ad-skipper/raw/main/apk/YT-Skip.apk)**.
2. Otvorte stiahnutý súbor a povoľte inštaláciu z neznámych zdrojov (prehliadač/Súbory).
   Google Play Protect môže upozorniť na neznámu appku – zvoľte „Aj tak nainštalovať“.
3. Otvorte appku **YT Skip** → **Otvoriť nastavenia prístupnosti** → nájdite **YT Skip**
   (niekedy v časti „Stiahnuté aplikácie“ / „Nainštalované služby“) a zapnite ju.
4. **Android 13 a novší:** ak je prepínač sivý s hláškou „Obmedzené nastavenie“:
   v appke ťuknite na **Otvoriť informácie o aplikácii** → vpravo hore **⋮** →
   **Povoliť obmedzené nastavenia** → vráťte sa a službu zapnite.
5. Pustite si video na YouTube. Keď sa reklama preskočí, zobrazí sa krátka správa
   „⏭ Reklama preskočená“ (dá sa vypnúť v appke).

### „App blocked to protect your device“

Play Protect blokuje appky mimo Obchodu Play, ktoré používajú službu prístupnosti, a na
novších Androidoch často chýba tlačidlo „Aj tak nainštalovať“. Možnosti:

- **Dočasne vypnúť kontrolu:** Obchod Play → profil → Play Protect → ⚙ → vypnúť
  „Kontrolovať aplikácie pomocou Play Protect“ → nainštalovať → kontrolu zapnúť späť
  (ak potom appku označí, zvoľte „Ignorovať“ / „Ponechať“).
- **Cez ADB priamo z telefónu (Termux, Android 11+):** Možnosti pre vývojárov →
  Bezdrôtové ladenie → „Spárovať zariadenie pomocou kódu“, potom v Termuxe:
  ```bash
  pkg install android-tools wget
  wget https://github.com/gstaron/yt-ad-skipper/raw/main/apk/YT-Skip.apk
  adb pair IP:PORT_PARIS      # 6-miestny kód z okna párovania
  adb connect IP:PORT         # IP:port z hlavnej obrazovky Bezdrôtového ladenia
  adb install YT-Skip.apk
  ```
  (alebo `adb install YT-Skip.apk` z počítača cez USB ladenie).
- Ak je zapnutá **Rozšírená ochrana** (Advanced Protection, Android 16), inštaláciu mimo
  Obchodu Play blokuje úplne – treba ju vypnúť.

> **Xiaomi / Samsung / Huawei a pod.:** ak to po čase prestane fungovať, systém službu
> „uspal“. V nastaveniach batérie pre YT Skip vypnite optimalizáciu / povoľte beh na pozadí.

## Verzie a návrat k 1.0

| Verzia | Kde | Balíček |
|---|---|---|
| 1.0 – pôvodná, overená | git tag `v1.0` (`apk/YT-Skip.apk` v ňom) | `sk.adskipper` |
| 1.1 – opravy chýb z code review | commit „YT Skip 1.1: oprava chýb z code review“ | `sk.adskipper.next` |
| 1.4 – opravy z review + znovuotvorenie videa + návrat celej obrazovky | `apk/YT-Skip.apk` | `sk.adskipper` |

APK z rôznych zostavení majú rôzny podpis, novšia sa preto nedá nainštalovať cez staršiu
s rovnakým balíčkom. Aby mohla zostať nainštalovaná aj 1.0, dá sa novšia verzia zostaviť
s iným `applicationId` (napr. `sk.adskipper.v13`) – potom sú to dve samostatné appky.
Zapnutá má byť vždy **len jedna** služba prístupnosti. Návrat k 1.0: v Settings →
Accessibility vypnite novšiu a zapnite pôvodnú **YT Skip**.

## Ako to funguje

- `SkipAdService` je `AccessibilityService` obmedzená len na balíčky
  `com.google.android.youtube` a `com.google.android.apps.youtube.music`.
- Pri každej zmene obrazovky YouTube (max. ~5× za sekundu + jedna kontrola chvíľu po
  poslednej zmene) prehľadá strom prvkov a hľadá tlačidlo:
  1. podľa známych ID (`skip_ad_button`, `modern_skip_ad_text`, …),
  2. podľa ID obsahujúceho `skip_ad`,
  3. podľa presného textu/popisu (`Skip`, `Skip ads`, `Preskočiť`, `Přeskočit`, … – viac jazykov),
     ale iba v prehrávači alebo počas reklamy; samotné „Skip“ musí spĺňať oboje.
- Tlačidlá s číslicami, aj vo vnorených prvkoch (odpočítavanie „Preskočiť o 5 s“), ignoruje –
  ešte nie sú aktívne.
- Ťukne cez `ACTION_CLICK`; ak tlačidlo zostane, druhý pokus spraví gestom (fyzický „tap“
  na stred tlačidla), ale len ak YouTube na tom mieste nič neprekrýva. Nikdy neťuká, keď by
  dotyk dostal veľký prvok (napr. celý prehrávač), aby omylom neotvorila stránku inzerenta.
- Reklamu ráta ako preskočenú, až keď tlačidlo po ťuknutí zmizne. Po 4 neúspešných pokusoch
  skúša už len raz za 10 s.
- Appka nemá povolenie na internet – nič nikam neposiela.

V appke je prepínač na dočasné vypnutie, prepínač správy po preskočení a počítadlo
preskočených reklám.

### Znova otvoriť video, keď začne reklama (predvolene zapnuté)

Po opakovanom zavretí a otvorení videa ho YouTube často spustí už bez reklamy. Reklamu
na začiatku videa preto služba nepreskakuje, ale video otvára znova:

1. kým ste v zozname, pamätá si viditeľné dlaždice videí (ich popis „Názov - dĺžka - kanál - …“);
   YouTube pri ťuknutí na dlaždicu neposiela udalosť kliknutia, preto sa nesleduje ťuknutie,
2. keď sa otvorí prehrávač (`watch_player` aspoň na polovicu šírky – na šírku zaberá ~70 %)
   a do 15 s sa v ňom objaví
   reklama (ID `ad_progress_text`, odznak `Ad`/`Sponsored`, …), zistí názov videa
   (text, ktorým začína popis niektorej zapamätanej dlaždice),
3. stlačí **Späť**, zavrie miniprehrávač (`Close minimized player`) – inak by sa video
   len zväčšilo a reklama bežala ďalej – a ťukne na dlaždicu s tým istým názvom,
4. opakuje to, kým sa video nespustí bez reklamy, najviac 10× – potom reklamu preskočí.

Na celej obrazovke video nezatvára (Späť by celú obrazovku zrušilo) – reklamu len preskočí.

Reklamy počas behu videa (po úvodných 15 s) sa preskakujú ako zvyčajne. Funguje len pre
videá otvorené ťuknutím na dlaždicu v appke YouTube; pri videu z odkazu, zo súvisiacich
videí na stránke videa či v YouTube Music sa reklama len preskočí.
Logika rozpoznania je v `AdMatcher.java`; v `adb logcat -s YTSkip` vidno každý pokus.

### Návrat celej obrazovky po reklame

YouTube pri reklame niekedy zruší celú obrazovku. Ak bolo video pred reklamou na celej
obrazovke (stačí do 3 s pred jej začiatkom), po skončení reklamy – preskočenej aj
nepreskočiteľnej – ju služba vráti: jedným ťuknutím pod stred videa ukáže ovládanie
(nie na Play/Pauza, nikdy dvakrát rýchlo po sebe – to by video posunulo) a ťukne na
„Enter fullscreen“. Ak tlačidlo nenájde, skúsi potiahnuť po videu nahor a do logu
vypíše prvky prehrávača. Počas ďalšej reklamy za sebou neťuká, čaká na jej koniec.

## Obmedzenia

- Funguje v **aplikácii YouTube** (aj YouTube Music), nie v prehliadači ani na Android TV
  ovládanom diaľkovým ovládačom.
- Reklamy bez tlačidla „Preskočiť“ (krátke 6 s „bumper“ reklamy, nepreskočiteľné reklamy)
  prebehnú celé – presne ako doteraz.
- YouTube občas mení vzhľad prehrávača. Ak to po aktualizácii YouTube prestane fungovať,
  stačí väčšinou doplniť nové ID alebo text do `SkipMatcher.java`.
  Pomôže výpis z `adb logcat -s YTSkip` alebo nástroj
  [Layout Inspector / `uiautomator dump`](https://developer.android.com/studio/debug/layout-inspector)
  počas reklamy.

## Zostavenie zo zdrojákov

Treba JDK 17+ a Android SDK (platforma 35):

```bash
export ANDROID_HOME=/cesta/k/android-sdk   # alebo súbor local.properties so sdk.dir=...
./gradlew testDebugUnitTest assembleRelease
# výsledok: app/build/outputs/apk/release/app-release.apk
```

Release build je podpísaný debug kľúčom (je to osobná appka na sideload). APK zostavené
na inom počítači bude mať iný podpis – pred inštaláciou novej verzie bude treba starú
odinštalovať.

## Štruktúra

```
app/src/main/java/sk/adskipper/
  SkipAdService.java   – služba prístupnosti, hľadá a ťuká na tlačidlo
  SkipMatcher.java     – rozpoznanie tlačidla podľa ID / textu (čistá Java, s testami)
  AdMatcher.java       – rozpoznanie reklamy, dlaždíc a miniprehrávača (čistá Java, s testami)
  TapTracker.java      – opakovanie ťuknutí a počítanie reklám (čistá Java, s testami)
  MainActivity.java    – obrazovka so stavom, nastaveniami a počítadlom
  Prefs.java           – nastavenia a počítadlo
app/src/main/res/xml/accessibility_service_config.xml – konfigurácia služby
app/src/test/…         – unit testy
apk/YT-Skip.apk        – hotové APK aktuálnej verzie
```
