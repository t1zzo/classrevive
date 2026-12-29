# ClassRevive

**Recupera Java legible a partir de código compilado, y sabe cuánto de él es correcto.**

[English](README.md) | [Português (Brasil)](README.pt-BR.md) | Español | [Italiano](README.it.md) | [Français](README.fr.md)

[Descargar](https://github.com/t1zzo/classrevive/releases/latest) · [Primeros pasos](docs/getting-started.md) · [Para agentes de IA](docs/mcp.md) · [Línea de comandos](docs/cli-reference.md) · [Cambios](CHANGELOG.md)

![La aplicación de escritorio de ClassRevive mostrando una clase descompilada de Gson: el árbol de paquetes a la izquierda, el código seleccionado con un punto verde de ida y vuelta junto a cada método en el centro, y el nivel de confianza y la evidencia de la clase a la derecha](docs/images/desktop-class-dark.png)

Un descompilador te da un Java que parece correcto. ClassRevive lo comprueba. Ejecuta cuatro descompiladores (CFR, Vineflower, Procyon y JADX), recompila lo que escribieron, compara cada método con el bytecode original y se queda con la versión que respaldan las pruebas. Cada clase lleva un nivel de confianza:

| Nivel | Significado |
|---|---|
| `EXACT` | Recompila con todas las firmas, y cada cuerpo de método es idéntico o equivalente al original |
| `CLOSE` | Todas las firmas coinciden, pero algunos cuerpos difieren tras recompilar |
| `PER_FILE` | El resultado completo no compila; el archivo de esta clase sí, contra las clases originales |
| `PARTIAL` | Faltan firmas, o los cuerpos no se recompilaron |
| `UNVERIFIED` | No recompilada: su archivo tiene errores de compilación o no existe |

Úsalo desde una aplicación de escritorio, la línea de comandos o un agente de IA. Funciona en tu ordenador y **nunca ejecuta el código que analiza**.

> La documentación de referencia está en inglés; este README está traducido. Si hay alguna diferencia, prevalece la versión en inglés.

## Inicio rápido

Necesitas un **JDK** de Java 21 (no basta un JRE), porque ClassRevive usa javac para comprobar sus resultados. [Eclipse Temurin 21](https://adoptium.net) funciona en Windows, Linux y macOS.

Descarga el zip de la [última versión](https://github.com/t1zzo/classrevive/releases/latest), descomprímelo donde quieras y elige:

**Escritorio.** Abre `bin/classrevive-gui` (en Windows, doble clic en `bin\classrevive-gui.bat`), suelta un archivo en la ventana y pulsa **F5**.

**Línea de comandos.**

```bash
bin/classrevive decompile app.jar --engines all
```

Esto crea una carpeta nueva, `app-classrevive/`, con el código (`selection/sources/`), un proyecto para IDE (`project/`) y un mapa de confianza para abrir en el navegador (`report.html`). Las carpetas existentes nunca se sobrescriben.

**Agente de IA.** Con Claude Code, por ejemplo:

```bash
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

Después pide: *"Descompila C:\samples\app.jar y dime qué envía por la red."* Otros clientes: [ClassRevive para agentes de IA](docs/mcp.md).

Para compilar desde el código fuente, ejecuta `./gradlew :cli:installDist` con JDK 21; los lanzadores quedan en `modules/cli/build/install/classrevive/bin/`.

## Para agentes de IA

`classrevive mcp` es un servidor [Model Context Protocol](https://modelcontextprotocol.io) con 16 herramientas: descompilar, buscar, leer código y bytecode lado a lado, encontrar usos y llamadores, ver qué alcanza un programa fuera de sí mismo, renombrar clases.

Una de ellas resuelve el problema de dejar que un modelo reescriba código descompilado: el código incorrecto también puede leerse bien. `check_source` recibe la versión del modelo de una clase, la compila contra las demás clases originales del programa y compara cada método con el bytecode original:

```text
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

El agente corrige el método y vuelve a intentarlo hasta que la respuesta es `PROVED`. Instalación, herramientas y seguridad: [docs/mcp.md](docs/mcp.md).

## Qué abre

| Entrada | Notas |
|---|---|
| `.class`, `.jar` | Jars multi-release, jars con bibliotecas dentro, clases cuyos nombres solo difieren en mayúsculas |
| Una carpeta de clases | `build/classes`, `target/classes`, un jar descomprimido: un solo programa |
| `.war`, `.ear`, jars de Spring Boot | Las clases de la propia aplicación, comprobadas contra las bibliotecas que lleva |
| `.jmod`, imágenes de jlink y jpackage | Los módulos del programa, del archivo `lib/modules` de la imagen |
| `.apk`, `.dex`, `.aab`, `.apks`, `.xapk`, `.apkm`, `.aar` | El código Dalvik se convierte con dex2jar |
| `.zip`, `.tar`, `.tar.gz` | Con jars o clases dentro |
| `.exe` y otros ejecutables | Cuando hay un jar dentro (Launch4j, exe4j, JSmooth) |

`classrevive identify <archivo>` dice qué es cualquier archivo y si contiene Java. Detalles: [entradas](docs/cli-reference.md#executables-bundles-and-android-inputs).

## Código ofuscado

ClassRevive nombra las técnicas que ve y el ofuscador al que apuntan, con una puntuación y los motivos, y deshace lo que puede antes de descompilar:

- **Por nombre:** Skidfuscator, Aidsfuscator, Radon 2 y Zelix KlassMaster 27, cuando el diagnóstico es lo bastante seguro.
- **Por comportamiento, sea cual sea la herramienta:** cadenas cifradas, números ocultos y llamadas a métodos escondidas tras `invokedynamic`. El decodificador se encuentra en el programa y lo evalúa un pequeño intérprete con límites, nunca la JVM. [Cómo funciona y sus límites](docs/generic-deobfuscation.md).
- **Flujo de control:** métodos aplanados, condiciones constantes y código muerto. [Detalles](docs/control-flow.md).
- **Nombres que Java no puede escribir:** clases ocultas en el paquete sin nombre, clases llamadas `if` o `do`, métodos como `constructor-impl`. Se renombran en todo el programa a la vez, para que el código pueda compilar. [Detalles](docs/portable-names.md).
- **Nombres:** restaurados desde un mapeo de ProGuard, R8 o yGuard si lo tienes; si no, deducidos con `--infer-names` y marcados como conjeturas.

El verificador de la JVM comprueba cada clase reescrita sin inicializarla. Las cuatro reversiones por nombre son las más probadas; la genérica se niega a actuar sin pruebas claras, así que algunas entradas se quedan como estaban.

## Todo lo demás

| Área | Qué obtienes |
|---|---|
| Aplicación de escritorio | Un solo cuadro que encuentra clases, comandos y miembros, explorador de clases con filtro de confianza, progreso en vivo, marcas por método, comparación lado a lado entre motores, usos, jerarquía de llamadas, búsqueda mientras escribes, cuatro temas, inglés y portugués ([guía](docs/getting-started.md#4-the-desktop-application)) |
| Mejor que un solo motor | Archivos y métodos de distintos motores combinados, errores de compilación reparados dentro de los métodos, cada cambio conservado solo si las pruebas mejoran ([cómo](ARCHITECTURE.md#selection-and-composition)) |
| Bibliotecas que faltan | Pasa las tuyas con `--classpath`; si no, se deducen sustitutas y el resultado lo indica ([límites](docs/cli-reference.md#selection-evidence-and-limits)) |
| Diagnóstico | Pistas de reflexión, carga de clases y criptografía, huella del compilador, bibliotecas conocidas, análisis opcional de código nativo con Ghidra ([diagnose](docs/cli-reference.md#diagnose)) |
| Informes | Texto, JSON con un esquema estable y un mapa HTML autónomo ([formato](docs/reports.md)) |
| Quinto motor | JD-Core, desde un jar que tú aportas; se usa solo cuando no es peor ([JD-Core](docs/jd-core.md)) |

## Benchmarks

La tabla de resultados descompila bibliotecas reales de código abierto descargadas de Maven Central y verificadas con SHA-256. Ninguna regla de ClassRevive se ajustó con los dos conjuntos de validación (*holdout*). Medido el 28/12/2026 con ClassRevive 1.0.0, con los cuatro motores más la selección combinada, en Windows con el JDK 21:

| Conjunto | Bibliotecas | Compilan completas | Firmas | Cuerpos, biblioteca completa | Cuerpos, con crédito por archivo |
|---|---:|---:|---:|---:|---:|
| `holdout` | 3 | 3/3 | 2372/2375 (99,8 %) | 1752/1765 (99,2 %) | 1752/1765 (99,2 %) |
| `holdout2` | 13 | 5/13 | 21 583/52 080 (41,4 %) | 8774/38 445 (22,8 %) | 35 972/38 445 (93,5 %) |

- **Compilan completas**: el código seleccionado de toda la biblioteca compila con javac contra las dependencias que declara. En `holdout2`, a 8 de las 13 bibliotecas todavía les quedan entre 1 y 33 errores de javac.
- **Firmas**: clases, campos y métodos cuya estructura coincide con el original, contados sobre las clases que javac generó; una biblioteca que no compila aporta poco aquí.
- **Cuerpos, biblioteca completa**: cuerpos de método idénticos o equivalentes al original tras la recompilación, contados solo en las bibliotecas que compilan completas. El denominador es cada cuerpo de método del original.
- **Cuerpos, con crédito por archivo**: lo mismo, pero cada archivo de una biblioteca que no compila también se compila por separado contra las clases originales, y sus cuerpos cuentan cuando ese archivo compila. Mide cuánto del código es correcto archivo por archivo, no un programa que puedas reconstruir.

El mejor motor por sí solo, Vineflower, llega a 31 408/38 445 (81,6 %) en esta última medida, en `holdout2`.

Ninguna de estas cifras mide el comportamiento, y no dicen nada seguro sobre otras entradas, sobre todo las ofuscadas.

Reprodúcelas con una copia del repositorio y el JDK 21:

```bash
./gradlew :cli:scoreboard -PscoreboardSet=holdout
./gradlew :cli:scoreboard -PscoreboardSet=holdout2
```

Cada ejecución escribe `build/scoreboard/<set>-<timestamp>/benchmark.md`. Las cifras por biblioteca, el conjunto `dev` y cómo leer cada columna están en [docs/benchmarks.md](docs/benchmarks.md) (en inglés).

## Qué no hace

- **No demuestra el comportamiento.** Un bytecode igual es una prueba fuerte, no una demostración de que el programa se comporte igual en todas partes. Los resultados siempre dicen `NOT_VERIFIED` para el comportamiento.
- **No recupera lo que la compilación descartó:** comentarios, formato, a menudo los nombres de las variables locales, y los nombres que eliminó un ofuscador.
- **No es un antivirus ni un sandbox.** Sus procesos auxiliares contienen fallos, no código hostil.
- **No convierte código nativo en Java.** Los programas compilados por adelantado (GraalVM native-image) no guardan bytecode que recuperar.
- Las clases creadas para Java 22 o posterior solo se comprueban si también hay instalado un JDK de esa versión ([cómo se encuentra](docs/getting-started.md#java-22-and-newer)).

## Cómo funciona

```text
entrada ── leída como datos, nunca ejecutada
  │
  ▼
normalizar ── dex2jar para Android · carpetas de clases y bibliotecas · nombres portables
  │
  ▼
diagnosticar ── nombrar la ofuscación; revertir lo reconocido o demostrado
  │
  ▼
CFR · Vineflower · Procyon · JADX ── cada uno en su proceso
  │
  ▼
javac ── firmas por clase · ida y vuelta por método
  │
  ▼
elegir ── ordenar · mezclar archivos · reparar · combinar métodos · solo lo que no es peor
  │
  ▼
código + report.html / report.json + proyecto para IDE
```

Cada paso, y lo que se niega a hacer, está en [ARCHITECTURE.md](ARCHITECTURE.md).

## Seguridad y uso responsable

ClassRevive nunca ejecuta el código que analiza: no se inicializa ninguna clase analizada ni se invoca ningún método analizado. El bytecode se lee como datos, y algunos pases evalúan código constante puro en un intérprete estático acotado. Después de reescribir el bytecode (por ejemplo, al revertir un ofuscador), las clases reescritas se enlazan, sin inicializarse nunca, en una JVM auxiliar separada para que el verificador de la JVM pueda comprobarlas. Los descompiladores, javac y los demás pasos pesados se ejecutan en JVM auxiliares separadas con límites de tiempo, memoria y salida. Eso es aislamiento de fallos, **no un sandbox del sistema operativo**: analiza los archivos deliberadamente hostiles dentro de una máquina virtual.

Analiza solo software que tengas derecho a analizar: tu propio código, código abierto o casos que tu licencia o la ley permitan. Lee el [aviso legal](DISCLAIMER.md) antes de usar ClassRevive con software de terceros, y consulta [SECURITY.md](SECURITY.md) para informar de una vulnerabilidad. Por favor, no adjuntes binarios privados o propietarios en issues públicas.

Los nombres de ofuscadores y productos (Zelix KlassMaster, Allatori, DashO, Stringer, ProGuard, R8, Skidfuscator, Aidsfuscator y otros) pertenecen a sus propietarios. ClassRevive no está afiliado a ninguno de ellos, y su detección es heurística.

## Documentación

- **Uso:** [Primeros pasos](docs/getting-started.md) · [Línea de comandos](docs/cli-reference.md) · [Agentes de IA](docs/mcp.md) · [Informes](docs/reports.md)
- **Ofuscación:** [Detección](docs/obfuscation-detection.md) · [Reversión genérica](docs/generic-deobfuscation.md) · [Flujo de control](docs/control-flow.md) · [Radon y yGuard](docs/radon-yguard.md) · [Zelix KlassMaster 27](docs/zelix-klassmaster.md) · [Nombres deducidos](docs/inferred-names.md)
- **El proyecto:** [Arquitectura](ARCHITECTURE.md) · [Estado](docs/status.md) · [Benchmarks](docs/benchmarks.md) · [Cambios](CHANGELOG.md)
- **Experimental:** [API de pases](docs/pass-sdk.md) · [Sandbox](docs/sandbox.md) · [Protocolo de comportamiento](docs/behavior-protocol.md)

## Contribuir

Los informes de errores, los casos de prueba y las pull requests son bienvenidos; consulta [CONTRIBUTING.md](CONTRIBUTING.md). La comprobación completa es `./gradlew test :cli:installDist :cli:distZip`. Un caso de fallo reducido a partir de tu propio código o de código con licencia abierta, mediante el [laboratorio de fallos](docs/cli-reference.md#failure-lab), es el informe de error más útil.

## Licencia

ClassRevive se distribuye bajo la [ClassRevive License 1.0](LICENSE): uso libre, incluso comercial, modificación y redistribución con atribución; los forks no pueden usar el nombre ni la identidad visual de ClassRevive. La distribución incluye CFR (MIT), Vineflower, Procyon y JADX (Apache-2.0), ASM (BSD-3-Clause), FlatLaf (Apache-2.0), RSyntaxTextArea (BSD-3-Clause), dex2jar (Apache-2.0) y otras bibliotecas bajo sus propias licencias; consulta [NOTICE](NOTICE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) y [third-party-licenses/](third-party-licenses/). El motor opcional JD-Core no forma parte de la distribución: usted aporta su jar (GPL-3.0) y se ejecuta en su propia JVM; vea [docs/jd-core.md](docs/jd-core.md) (en inglés).
