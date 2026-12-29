# ClassRevive

**Retrouvez du Java lisible à partir de code compilé, et sachez quelle part en est juste.**

[English](README.md) | [Português (Brasil)](README.pt-BR.md) | [Español](README.es.md) | [Italiano](README.it.md) | Français

[Télécharger](https://github.com/t1zzo/classrevive/releases/latest) · [Premiers pas](docs/getting-started.md) · [Pour les agents IA](docs/mcp.md) · [Ligne de commande](docs/cli-reference.md) · [Nouveautés](CHANGELOG.md)

![L'application de bureau ClassRevive affichant une classe Gson décompilée : l'arborescence des paquets à gauche, le code retenu avec une pastille verte d'aller-retour à côté de chaque méthode au centre, et le niveau de confiance et les preuves de la classe à droite](docs/images/desktop-class-dark.png)

Un décompilateur vous donne du Java qui a l'air juste. ClassRevive le vérifie. Il lance quatre décompilateurs (CFR, Vineflower, Procyon et JADX), recompile ce qu'ils ont écrit, compare chaque méthode au bytecode d'origine et garde la version que les preuves soutiennent. Chaque classe porte un niveau de confiance :

| Niveau | Signification |
|---|---|
| `EXACT` | Se recompile avec toutes les signatures, et chaque corps de méthode est identique ou équivalent à l'original |
| `CLOSE` | Toutes les signatures correspondent, mais certains corps diffèrent après recompilation |
| `PER_FILE` | Le résultat complet ne compile pas ; le fichier de cette classe compile, avec les classes d'origine |
| `PARTIAL` | Il manque des signatures, ou les corps n'ont pas été recompilés |
| `UNVERIFIED` | Non recompilée : son fichier a des erreurs de compilation ou n'existe pas |

Utilisez-le depuis une application de bureau, la ligne de commande ou un agent IA. Il tourne sur votre ordinateur et **n'exécute jamais le code qu'il analyse**.

> La documentation de référence est en anglais ; ce README est traduit. En cas de différence, la version anglaise fait foi.

## Démarrage rapide

Il faut un **JDK** Java 21 (un JRE ne suffit pas), car ClassRevive utilise javac pour vérifier ses résultats. [Eclipse Temurin 21](https://adoptium.net) fonctionne sous Windows, Linux et macOS.

Téléchargez le zip de la [dernière version](https://github.com/t1zzo/classrevive/releases/latest), décompressez-le où vous voulez et choisissez :

**Bureau.** Ouvrez `bin/classrevive-gui` (sous Windows, double-cliquez sur `bin\classrevive-gui.bat`), déposez un fichier dans la fenêtre et appuyez sur **F5**.

**Ligne de commande.**

```bash
bin/classrevive decompile app.jar --engines all
```

Un nouveau dossier, `app-classrevive/`, reçoit les sources (`selection/sources/`), un projet pour IDE (`project/`) et une carte de confiance à ouvrir dans un navigateur (`report.html`). Les dossiers existants ne sont jamais écrasés.

**Agent IA.** Avec Claude Code, par exemple :

```bash
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

Demandez ensuite : *« Décompile C:\samples\app.jar et dis-moi ce qu'il envoie sur le réseau. »* Autres clients : [ClassRevive pour les agents IA](docs/mcp.md).

Pour compiler depuis les sources, lancez `./gradlew :cli:installDist` avec le JDK 21 ; les lanceurs se trouvent dans `modules/cli/build/install/classrevive/bin/`.

## Pour les agents IA

`classrevive mcp` est un serveur [Model Context Protocol](https://modelcontextprotocol.io) avec 16 outils : décompiler, chercher, lire le source et le bytecode côte à côte, trouver les usages et les appelants, voir ce qu'un programme atteint en dehors de lui-même, renommer des classes.

L'un d'eux règle le problème posé par un modèle qui réécrit du code décompilé : un code faux peut aussi être agréable à lire. `check_source` prend la version du modèle pour une classe, la compile avec les autres classes d'origine du programme et compare chaque méthode au bytecode d'origine :

```text
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

L'agent corrige la méthode et recommence jusqu'à ce que la réponse soit `PROVED`. Installation, outils et sécurité : [docs/mcp.md](docs/mcp.md).

## Ce qu'il ouvre

| Entrée | Remarques |
|---|---|
| `.class`, `.jar` | Jars multi-release, jars contenant des bibliothèques, classes dont les noms ne diffèrent que par la casse |
| Un dossier de classes | `build/classes`, `target/classes`, un jar décompressé : un seul programme |
| `.war`, `.ear`, jars Spring Boot | Les classes de l'application elle-même, vérifiées avec les bibliothèques qu'elle embarque |
| `.jmod`, images jlink et jpackage | Les modules du programme, lus dans le fichier `lib/modules` de l'image |
| `.apk`, `.dex`, `.aab`, `.apks`, `.xapk`, `.apkm`, `.aar` | Le code Dalvik est converti avec dex2jar |
| `.zip`, `.tar`, `.tar.gz` | Avec des jars ou des classes à l'intérieur |
| `.exe` et autres exécutables | Quand un jar s'y trouve (Launch4j, exe4j, JSmooth) |

`classrevive identify <fichier>` dit ce qu'est n'importe quel fichier et s'il contient du Java. Détails : [entrées](docs/cli-reference.md#executables-bundles-and-android-inputs).

## Code obfusqué

ClassRevive nomme les techniques qu'il voit et l'obfuscateur qu'elles désignent, avec un score et les raisons, et défait ce qu'il peut avant de décompiler :

- **Par nom :** Skidfuscator, Aidsfuscator, Radon 2 et Zelix KlassMaster 27, quand le diagnostic est assez sûr.
- **Par comportement, quel que soit l'outil :** chaînes chiffrées, nombres cachés et appels de méthode dissimulés derrière `invokedynamic`. Le décodeur est trouvé dans le programme et évalué par un petit interpréteur borné, jamais par la JVM. [Fonctionnement et limites](docs/generic-deobfuscation.md).
- **Flot de contrôle :** méthodes aplaties, conditions constantes et code mort. [Détails](docs/control-flow.md).
- **Noms que Java ne peut pas écrire :** classes cachées dans le package sans nom, classes appelées `if` ou `do`, méthodes comme `constructor-impl`. Ils sont renommés dans tout le programme à la fois, pour que le code puisse compiler. [Détails](docs/portable-names.md).
- **Noms :** restaurés depuis un mapping ProGuard, R8 ou yGuard si vous en avez un ; sinon déduits avec `--infer-names` et marqués comme des suppositions.

Chaque classe réécrite est contrôlée par le vérificateur de la JVM sans être initialisée. Les quatre inversions par nom sont les mieux testées ; l'inversion générique refuse d'agir sans preuve claire, si bien que certaines entrées restent telles quelles.

## Tout le reste

| Domaine | Ce que vous obtenez |
|---|---|
| Application de bureau | Un seul champ pour trouver classes, commandes et membres, explorateur de classes avec filtre de confiance, progression en direct, marques par méthode, comparaison côte à côte des moteurs, usages, hiérarchie d'appels, recherche au fil de la frappe, quatre thèmes, anglais et portugais ([guide](docs/getting-started.md#4-the-desktop-application)) |
| Mieux qu'un seul moteur | Fichiers et méthodes de différents moteurs combinés, erreurs de compilation réparées dans le corps des méthodes, chaque changement gardé seulement si les preuves s'améliorent ([comment](ARCHITECTURE.md#selection-and-composition)) |
| Bibliothèques manquantes | Fournissez les vôtres avec `--classpath` ; sinon des remplaçantes sont déduites et le résultat le signale ([limites](docs/cli-reference.md#selection-evidence-and-limits)) |
| Diagnostic | Indices de réflexion, de chargement de classes et de cryptographie, empreinte du compilateur, bibliothèques connues, tri facultatif du code natif avec Ghidra ([diagnose](docs/cli-reference.md#diagnose)) |
| Rapports | Texte, JSON au schéma stable et carte HTML autonome ([format](docs/reports.md)) |
| Cinquième moteur | JD-Core, depuis un jar que vous fournissez ; utilisé seulement quand il n'est pas moins bon ([JD-Core](docs/jd-core.md)) |

## Benchmarks

Le tableau des scores décompile de vraies bibliothèques open source téléchargées depuis Maven Central et vérifiées par SHA-256. Aucune règle de ClassRevive n'a été ajustée sur les deux ensembles de validation (*holdout*). Mesuré le 28/12/2026 avec ClassRevive 1.0.0, avec les quatre moteurs plus la sélection combinée, sous Windows avec le JDK 21 :

| Ensemble | Bibliothèques | Compilent en entier | Signatures | Corps, bibliothèque entière | Corps, avec crédit par fichier |
|---|---:|---:|---:|---:|---:|
| `holdout` | 3 | 3/3 | 2 372/2 375 (99,8 %) | 1 752/1 765 (99,2 %) | 1 752/1 765 (99,2 %) |
| `holdout2` | 13 | 5/13 | 21 583/52 080 (41,4 %) | 8 774/38 445 (22,8 %) | 35 972/38 445 (93,5 %) |

- **Compilent en entier** : le code retenu de toute la bibliothèque compile avec javac par rapport aux dépendances qu'elle déclare. Sur `holdout2`, il reste encore de 1 à 33 erreurs javac à 8 bibliothèques sur 13.
- **Signatures** : classes, champs et méthodes dont la structure correspond à l'original, comptés sur les classes émises par javac ; une bibliothèque qui ne compile pas y contribue peu.
- **Corps, bibliothèque entière** : corps de méthode identiques ou équivalents à l'original après recompilation, comptés uniquement pour les bibliothèques qui compilent en entier. Le dénominateur est l'ensemble des corps de méthode de l'original.
- **Corps, avec crédit par fichier** : même chose, mais chaque fichier d'une bibliothèque qui ne compile pas est aussi compilé seul par rapport aux classes d'origine, et ses corps comptent lorsque ce fichier compile. Cela mesure quelle part du code est juste fichier par fichier, pas un programme que vous pouvez reconstruire.

Le meilleur moteur seul, Vineflower, atteint 31 408/38 445 (81,6 %) selon cette dernière mesure, sur `holdout2`.

Aucun de ces chiffres ne mesure le comportement, et ils ne disent rien de certain sur d'autres entrées, en particulier les entrées obfusquées.

Reproduisez-les avec une copie du dépôt et le JDK 21 :

```bash
./gradlew :cli:scoreboard -PscoreboardSet=holdout
./gradlew :cli:scoreboard -PscoreboardSet=holdout2
```

Chaque exécution écrit `build/scoreboard/<set>-<timestamp>/benchmark.md`. Les chiffres par bibliothèque, l'ensemble `dev` et la façon de lire chaque colonne se trouvent dans [docs/benchmarks.md](docs/benchmarks.md) (en anglais).

## Ce qu'il ne fait pas

- **Il ne prouve pas le comportement.** Un bytecode identique est un indice fort, pas la preuve que le programme se comporte partout de la même façon. Les résultats indiquent toujours `NOT_VERIFIED` pour le comportement.
- **Il ne ramène pas ce que la compilation a jeté :** les commentaires, la mise en forme, souvent les noms des variables locales, et les noms supprimés par un obfuscateur.
- **Ce n'est ni un antivirus ni un bac à sable.** Ses processus auxiliaires contiennent les pannes, pas le code hostile.
- **Il ne transforme pas le code natif en Java.** Les programmes compilés à l'avance (GraalVM native-image) ne contiennent pas de bytecode à retrouver.
- Les classes produites pour Java 22 ou plus récent ne sont vérifiées que si un JDK de cette version est aussi installé ([comment il est trouvé](docs/getting-started.md#java-22-and-newer)).

## Comment ça marche

```text
entrée ── lue comme des données, jamais exécutée
  │
  ▼
normaliser ── dex2jar pour Android · dossiers de classes et bibliothèques · noms portables
  │
  ▼
diagnostiquer ── nommer l'obfuscation ; inverser ce qui est reconnu ou prouvé
  │
  ▼
CFR · Vineflower · Procyon · JADX ── chacun dans son processus
  │
  ▼
javac ── signatures par classe · aller-retour par méthode
  │
  ▼
choisir ── classer · mélanger les fichiers · réparer · combiner les méthodes · seulement ce qui n'est pas moins bon
  │
  ▼
sources + report.html / report.json + projet pour IDE
```

Chaque étape, et ce qu'elle refuse de faire, est décrite dans [ARCHITECTURE.md](ARCHITECTURE.md).

## Sécurité et usage responsable

ClassRevive n'exécute jamais le code qu'il analyse : aucune classe analysée n'est initialisée et aucune méthode analysée n'est appelée. Le bytecode est lu comme des données, et certaines passes évaluent du code constant pur dans un interpréteur statique borné. Après la réécriture du bytecode (par exemple lors de l'inversion d'un obfuscateur), les classes réécrites sont liées, jamais initialisées, dans une JVM auxiliaire séparée afin que le vérificateur de la JVM puisse les contrôler. Les décompilateurs, javac et les autres étapes lourdes s'exécutent dans des JVM auxiliaires séparées, avec des limites de temps, de mémoire et de sortie. Il s'agit d'une isolation des pannes, **pas d'un bac à sable du système d'exploitation** : analysez les fichiers délibérément hostiles dans une machine virtuelle.

N'analysez que des logiciels que vous avez le droit d'analyser : votre propre code, du code open source, ou des cas que votre licence ou la loi autorisent. Lisez l'[avertissement](DISCLAIMER.md) avant d'utiliser ClassRevive sur des logiciels tiers, et consultez [SECURITY.md](SECURITY.md) pour signaler une vulnérabilité. Merci de ne pas joindre de binaires privés ou propriétaires aux issues publiques.

Les noms d'obfuscateurs et de produits (Zelix KlassMaster, Allatori, DashO, Stringer, ProGuard, R8, Skidfuscator, Aidsfuscator et autres) appartiennent à leurs propriétaires. ClassRevive n'est affilié à aucun d'entre eux, et sa détection est heuristique.

## Documentation

- **Utiliser :** [Premiers pas](docs/getting-started.md) · [Ligne de commande](docs/cli-reference.md) · [Agents IA](docs/mcp.md) · [Rapports](docs/reports.md)
- **Obfuscation :** [Détection](docs/obfuscation-detection.md) · [Inversion générique](docs/generic-deobfuscation.md) · [Flot de contrôle](docs/control-flow.md) · [Radon et yGuard](docs/radon-yguard.md) · [Zelix KlassMaster 27](docs/zelix-klassmaster.md) · [Noms déduits](docs/inferred-names.md)
- **Le projet :** [Architecture](ARCHITECTURE.md) · [État](docs/status.md) · [Benchmarks](docs/benchmarks.md) · [Nouveautés](CHANGELOG.md)
- **Expérimental :** [API des passes](docs/pass-sdk.md) · [Bac à sable](docs/sandbox.md) · [Protocole de comportement](docs/behavior-protocol.md)

## Contribuer

Les rapports de bogue, les cas de test et les pull requests sont les bienvenus ; voir [CONTRIBUTING.md](CONTRIBUTING.md). La vérification complète est `./gradlew test :cli:installDist :cli:distZip`. Un cas d'échec réduit à partir de votre propre code ou de code sous licence libre, via le [laboratoire des échecs](docs/cli-reference.md#failure-lab), est le rapport de bogue le plus utile.

## Licence

ClassRevive est distribué sous la [ClassRevive License 1.0](LICENSE) : utilisation libre, y compris commerciale, modification et redistribution avec mention de l'origine ; les forks ne peuvent pas utiliser le nom ni l'identité visuelle de ClassRevive. La distribution inclut CFR (MIT), Vineflower, Procyon et JADX (Apache-2.0), ASM (BSD-3-Clause), FlatLaf (Apache-2.0), RSyntaxTextArea (BSD-3-Clause), dex2jar (Apache-2.0) et d'autres bibliothèques sous leurs propres licences ; voir [NOTICE](NOTICE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) et [third-party-licenses/](third-party-licenses/). Le moteur optionnel JD-Core ne fait pas partie de la distribution : vous fournissez son jar (GPL-3.0) et il tourne dans sa propre JVM ; voir [docs/jd-core.md](docs/jd-core.md) (en anglais).
