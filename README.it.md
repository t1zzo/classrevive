# ClassRevive

**Recupera Java leggibile dal codice compilato, e sappi quanto è corretto.**

[English](README.md) | [Português (Brasil)](README.pt-BR.md) | [Español](README.es.md) | Italiano | [Français](README.fr.md)

[Scarica](https://github.com/t1zzo/classrevive/releases/latest) · [Primi passi](docs/getting-started.md) · [Per agenti IA](docs/mcp.md) · [Riga di comando](docs/cli-reference.md) · [Novità](CHANGELOG.md)

![L'applicazione desktop di ClassRevive che mostra una classe decompilata di Gson: l'albero dei pacchetti a sinistra, il codice selezionato con un pallino verde di andata e ritorno accanto a ogni metodo al centro, e il livello di affidabilità e le prove della classe a destra](docs/images/desktop-class-dark.png)

Un decompilatore ti dà un Java che sembra giusto. ClassRevive lo controlla. Esegue quattro decompilatori (CFR, Vineflower, Procyon e JADX), ricompila ciò che hanno scritto, confronta ogni metodo con il bytecode originale e tiene la versione sostenuta dalle prove. Ogni classe ha un livello di affidabilità:

| Livello | Significato |
|---|---|
| `EXACT` | Ricompila con tutte le firme, e ogni corpo di metodo è identico o equivalente all'originale |
| `CLOSE` | Tutte le firme corrispondono, ma alcuni corpi differiscono dopo la ricompilazione |
| `PER_FILE` | Il risultato intero non compila; il file di questa classe sì, contro le classi originali |
| `PARTIAL` | Mancano firme, o i corpi non sono stati ricompilati |
| `UNVERIFIED` | Non ricompilata: il suo file ha errori di compilazione o non esiste |

Usalo dall'applicazione desktop, dalla riga di comando o da un agente IA. Gira sul tuo computer e **non esegue mai il codice che analizza**.

> La documentazione di riferimento è in inglese; questo README è tradotto. In caso di differenze, fa fede la versione inglese.

## Avvio rapido

Serve un **JDK** Java 21 (non basta un JRE), perché ClassRevive usa javac per controllare i risultati. [Eclipse Temurin 21](https://adoptium.net) funziona su Windows, Linux e macOS.

Scarica lo zip dell'[ultima versione](https://github.com/t1zzo/classrevive/releases/latest), estrailo dove vuoi e scegli:

**Desktop.** Apri `bin/classrevive-gui` (su Windows, doppio clic su `bin\classrevive-gui.bat`), trascina un file nella finestra e premi **F5**.

**Riga di comando.**

```bash
bin/classrevive decompile app.jar --engines all
```

Crea una nuova cartella, `app-classrevive/`, con i sorgenti (`selection/sources/`), un progetto per IDE (`project/`) e una mappa di affidabilità da aprire nel browser (`report.html`). Le cartelle esistenti non vengono mai sovrascritte.

**Agente IA.** Con Claude Code, per esempio:

```bash
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

Poi chiedi: *"Decompila C:\samples\app.jar e dimmi che cosa invia in rete."* Altri client: [ClassRevive per agenti IA](docs/mcp.md).

Per compilare dai sorgenti, esegui `./gradlew :cli:installDist` con JDK 21; i programmi di avvio finiscono in `modules/cli/build/install/classrevive/bin/`.

## Per agenti IA

`classrevive mcp` è un server [Model Context Protocol](https://modelcontextprotocol.io) con 16 strumenti: decompilare, cercare, leggere sorgente e bytecode fianco a fianco, trovare usi e chiamanti, vedere che cosa raggiunge un programma fuori da sé, rinominare classi.

Uno di questi risolve il problema di far riscrivere a un modello del codice decompilato: anche il codice sbagliato può leggersi bene. `check_source` prende la versione del modello di una classe, la compila contro le altre classi originali del programma e confronta ogni metodo con il bytecode originale:

```text
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

L'agente corregge il metodo e riprova finché la risposta è `PROVED`. Installazione, strumenti e sicurezza: [docs/mcp.md](docs/mcp.md).

## Che cosa apre

| Ingresso | Note |
|---|---|
| `.class`, `.jar` | Jar multi-release, jar con librerie all'interno, classi i cui nomi differiscono solo per le maiuscole |
| Una cartella di classi | `build/classes`, `target/classes`, un jar estratto: un solo programma |
| `.war`, `.ear`, jar Spring Boot | Le classi dell'applicazione stessa, controllate con le librerie che contiene |
| `.jmod`, immagini jlink e jpackage | I moduli del programma, dal file `lib/modules` dell'immagine |
| `.apk`, `.dex`, `.aab`, `.apks`, `.xapk`, `.apkm`, `.aar` | Il codice Dalvik viene convertito con dex2jar |
| `.zip`, `.tar`, `.tar.gz` | Con jar o classi all'interno |
| `.exe` e altri eseguibili | Quando contengono un jar (Launch4j, exe4j, JSmooth) |

`classrevive identify <file>` dice che cos'è qualsiasi file e se contiene Java. Dettagli: [ingressi](docs/cli-reference.md#executables-bundles-and-android-inputs).

## Codice offuscato

ClassRevive indica le tecniche che vede e l'offuscatore a cui fanno pensare, con un punteggio e i motivi, e annulla ciò che può prima di decompilare:

- **Per nome:** Skidfuscator, Aidsfuscator, Radon 2 e Zelix KlassMaster 27, quando la diagnosi è abbastanza certa.
- **Per comportamento, qualunque sia lo strumento:** stringhe cifrate, numeri nascosti e chiamate di metodo nascoste dietro `invokedynamic`. Il decodificatore viene trovato nel programma e valutato da un piccolo interprete con limiti, mai dalla JVM. [Come funziona e i suoi limiti](docs/generic-deobfuscation.md).
- **Flusso di controllo:** metodi appiattiti, condizioni costanti e codice morto. [Dettagli](docs/control-flow.md).
- **Nomi che Java non può scrivere:** classi nascoste nel package senza nome, classi chiamate `if` o `do`, metodi come `constructor-impl`. Vengono rinominati in tutto il programma in una volta, così il codice può compilare. [Dettagli](docs/portable-names.md).
- **Nomi:** ripristinati da una mappatura ProGuard, R8 o yGuard, se ne hai una; altrimenti dedotti con `--infer-names` e segnati come ipotesi.

Ogni classe riscritta è controllata dal verificatore della JVM senza essere inizializzata. Le quattro inversioni per nome sono le più collaudate; quella generica si rifiuta di agire senza prove chiare, quindi alcuni ingressi restano com'erano.

## Tutto il resto

| Area | Che cosa ottieni |
|---|---|
| Applicazione desktop | Un unico campo che trova classi, comandi e membri, esploratore di classi con filtro di affidabilità, avanzamento in tempo reale, segni per metodo, confronto affiancato tra motori, usi, gerarchia delle chiamate, ricerca mentre scrivi, quattro temi, inglese e portoghese ([guida](docs/getting-started.md#4-the-desktop-application)) |
| Meglio di un solo motore | File e metodi di motori diversi combinati, errori di compilazione corretti dentro i metodi, ogni modifica tenuta solo se le prove migliorano ([come](ARCHITECTURE.md#selection-and-composition)) |
| Librerie mancanti | Passa le tue con `--classpath`; altrimenti vengono dedotte delle sostitute e il risultato lo dice ([limiti](docs/cli-reference.md#selection-evidence-and-limits)) |
| Diagnostica | Indizi di riflessione, caricamento di classi e crittografia, impronta del compilatore, librerie note, analisi facoltativa del codice nativo con Ghidra ([diagnose](docs/cli-reference.md#diagnose)) |
| Rapporti | Testo, JSON con uno schema stabile e una mappa HTML autonoma ([formato](docs/reports.md)) |
| Quinto motore | JD-Core, da un jar fornito da te; usato solo quando non è peggiore ([JD-Core](docs/jd-core.md)) |

## Benchmark

La classifica decompila librerie open source reali scaricate da Maven Central e verificate con SHA-256. Nessuna regola di ClassRevive è stata calibrata sui due insiemi di validazione (*holdout*). Misurato il 28/12/2026 con ClassRevive 1.0.0, con tutti e quattro i motori più la selezione combinata, su Windows con il JDK 21:

| Insieme | Librerie | Compilano per intero | Firme | Corpi, libreria intera | Corpi, con credito per file |
|---|---:|---:|---:|---:|---:|
| `holdout` | 3 | 3/3 | 2.372/2.375 (99,8%) | 1.752/1.765 (99,2%) | 1.752/1.765 (99,2%) |
| `holdout2` | 13 | 5/13 | 21.583/52.080 (41,4%) | 8.774/38.445 (22,8%) | 35.972/38.445 (93,5%) |

- **Compilano per intero**: il codice selezionato dell'intera libreria compila con javac rispetto alle dipendenze dichiarate. In `holdout2`, a 8 librerie su 13 restano ancora da 1 a 33 errori di javac.
- **Firme**: classi, campi e metodi la cui struttura corrisponde all'originale, contati sulle classi generate da javac; una libreria che non compila contribuisce poco a questo valore.
- **Corpi, libreria intera**: corpi di metodo identici o equivalenti all'originale dopo la ricompilazione, contati solo per le librerie che compilano per intero. Il denominatore è ogni corpo di metodo dell'originale.
- **Corpi, con credito per file**: lo stesso, ma ogni file di una libreria che non compila viene anche compilato da solo rispetto alle classi originali, e i suoi corpi contano quando quel file compila. Misura quanto del codice è corretto file per file, non un programma che puoi ricostruire.

Il miglior motore da solo, Vineflower, arriva a 31.408/38.445 (81,6%) in quest'ultima misura, su `holdout2`.

Nessuno di questi numeri misura il comportamento, e non dicono nulla di certo su altri input, soprattutto quelli offuscati.

Riproducili con una copia del repository e il JDK 21:

```bash
./gradlew :cli:scoreboard -PscoreboardSet=holdout
./gradlew :cli:scoreboard -PscoreboardSet=holdout2
```

Ogni esecuzione scrive `build/scoreboard/<set>-<timestamp>/benchmark.md`. I numeri per libreria, l'insieme `dev` e come leggere ogni colonna sono in [docs/benchmarks.md](docs/benchmarks.md) (in inglese).

## Che cosa non fa

- **Non dimostra il comportamento.** Un bytecode uguale è una prova forte, non una dimostrazione che il programma si comporti allo stesso modo ovunque. I risultati riportano sempre `NOT_VERIFIED` per il comportamento.
- **Non riporta ciò che la compilazione ha scartato:** commenti, formattazione, spesso i nomi delle variabili locali, e i nomi rimossi da un offuscatore.
- **Non è un antivirus né una sandbox.** I suoi processi ausiliari contengono i guasti, non il codice ostile.
- **Non trasforma codice nativo in Java.** I programmi compilati in anticipo (GraalVM native-image) non contengono bytecode da recuperare.
- Le classi create per Java 22 o successivo sono controllate solo se è installato anche un JDK di quella versione ([come viene trovato](docs/getting-started.md#java-22-and-newer)).

## Come funziona

```text
ingresso ── letto come dati, mai eseguito
  │
  ▼
normalizzare ── dex2jar per Android · cartelle di classi e librerie · nomi portabili
  │
  ▼
diagnosticare ── nominare l'offuscamento; annullare ciò che è riconosciuto o provato
  │
  ▼
CFR · Vineflower · Procyon · JADX ── ognuno nel proprio processo
  │
  ▼
javac ── firme per classe · andata e ritorno per metodo
  │
  ▼
scegliere ── ordinare · mescolare file · riparare · combinare metodi · solo ciò che non è peggiore
  │
  ▼
sorgenti + report.html / report.json + progetto per IDE
```

Ogni passo, e ciò che si rifiuta di fare, è descritto in [ARCHITECTURE.md](ARCHITECTURE.md).

## Sicurezza e uso responsabile

ClassRevive non esegue mai il codice che analizza: nessuna classe analizzata viene inizializzata e nessun metodo analizzato viene invocato. Il bytecode viene letto come dati, e alcuni passaggi valutano codice costante puro in un interprete statico limitato. Dopo la riscrittura del bytecode (per esempio con l'inversione di un offuscatore), le classi riscritte vengono collegate, mai inizializzate, in una JVM ausiliaria separata, così che il verificatore della JVM possa controllarle. I decompilatori, javac e gli altri passaggi pesanti girano in JVM ausiliarie separate con limiti di tempo, memoria e output. Si tratta di isolamento dei guasti, **non di una sandbox del sistema operativo**: analizza i file deliberatamente ostili all'interno di una macchina virtuale.

Analizza solo software che hai il diritto di analizzare: il tuo codice, codice open source o casi consentiti dalla tua licenza o dalla legge. Leggi l'[avvertenza legale](DISCLAIMER.md) prima di usare ClassRevive su software di terzi, e consulta [SECURITY.md](SECURITY.md) per segnalare una vulnerabilità. Per favore, non allegare binari privati o proprietari alle issue pubbliche.

I nomi di offuscatori e prodotti (Zelix KlassMaster, Allatori, DashO, Stringer, ProGuard, R8, Skidfuscator, Aidsfuscator e altri) appartengono ai rispettivi proprietari. ClassRevive non è affiliato con nessuno di essi, e il suo rilevamento è euristico.

## Documentazione

- **Uso:** [Primi passi](docs/getting-started.md) · [Riga di comando](docs/cli-reference.md) · [Agenti IA](docs/mcp.md) · [Rapporti](docs/reports.md)
- **Offuscamento:** [Rilevamento](docs/obfuscation-detection.md) · [Inversione generica](docs/generic-deobfuscation.md) · [Flusso di controllo](docs/control-flow.md) · [Radon e yGuard](docs/radon-yguard.md) · [Zelix KlassMaster 27](docs/zelix-klassmaster.md) · [Nomi dedotti](docs/inferred-names.md)
- **Il progetto:** [Architettura](ARCHITECTURE.md) · [Stato](docs/status.md) · [Benchmark](docs/benchmarks.md) · [Novità](CHANGELOG.md)
- **Sperimentale:** [API dei passi](docs/pass-sdk.md) · [Sandbox](docs/sandbox.md) · [Protocollo di comportamento](docs/behavior-protocol.md)

## Contribuire

Segnalazioni di bug, casi di test e pull request sono benvenuti; vedi [CONTRIBUTING.md](CONTRIBUTING.md). Il controllo completo è `./gradlew test :cli:installDist :cli:distZip`. Un caso di guasto ridotto a partire dal tuo codice o da codice con licenza aperta, tramite il [laboratorio dei guasti](docs/cli-reference.md#failure-lab), è la segnalazione di bug più utile.

## Licenza

ClassRevive è distribuito con la [ClassRevive License 1.0](LICENSE): libero da usare, anche a fini commerciali, da modificare e ridistribuire citando la fonte; i fork non possono usare il nome né l'identità visiva di ClassRevive. La distribuzione include CFR (MIT), Vineflower, Procyon e JADX (Apache-2.0), ASM (BSD-3-Clause), FlatLaf (Apache-2.0), RSyntaxTextArea (BSD-3-Clause), dex2jar (Apache-2.0) e altre librerie con le rispettive licenze; vedi [NOTICE](NOTICE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) e [third-party-licenses/](third-party-licenses/). Il motore opzionale JD-Core non fa parte della distribuzione: il suo jar lo fornite voi (GPL-3.0) e viene eseguito nella propria JVM; vedere [docs/jd-core.md](docs/jd-core.md) (in inglese).
