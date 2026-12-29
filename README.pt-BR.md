# ClassRevive

**Recupere Java legível a partir de código compilado, e saiba o quanto dele está certo.**

[English](README.md) | Português (Brasil) | [Español](README.es.md) | [Italiano](README.it.md) | [Français](README.fr.md)

[Baixar](https://github.com/t1zzo/classrevive/releases/latest) · [Guia para iniciantes](docs/guia-iniciante.md) · [Para agentes de IA](docs/mcp.md) · [Linha de comando](docs/cli-reference.md) · [Mudanças](CHANGELOG.md)

![O aplicativo desktop do ClassRevive mostrando uma classe descompilada do Gson: a árvore de pacotes à esquerda, o código escolhido com uma bolinha verde de recompilação ao lado de cada método no meio, e o nível de confiança e as evidências da classe à direita](docs/images/desktop-class-dark-pt-BR.png)

Um descompilador entrega um Java que parece certo. O ClassRevive confere. Ele roda quatro descompiladores (CFR, Vineflower, Procyon e JADX), recompila o que eles escreveram, compara cada método com o bytecode original e fica com a versão que as evidências sustentam. Cada classe vem com um nível de confiança:

| Nível | Significado |
|---|---|
| `EXACT` | Recompila com todas as assinaturas, e todo corpo de método é idêntico ou equivalente ao original |
| `CLOSE` | Todas as assinaturas batem, mas alguns corpos diferem depois de recompilar |
| `PER_FILE` | O resultado inteiro não compila; o arquivo desta classe compila, contra as classes originais |
| `PARTIAL` | Faltam assinaturas, ou os corpos não foram recompilados |
| `UNVERIFIED` | Não recompilada: o arquivo tem erros de compilação ou não existe |

Use pelo aplicativo desktop, pela linha de comando ou por um agente de IA. Ele roda no seu computador e **nunca executa o código que analisa**.

> A documentação de referência é em inglês; este README e o [guia para iniciantes](docs/guia-iniciante.md) são traduzidos. Se houver diferença, vale a versão em inglês.

## Começo rápido

Você precisa de um **JDK** Java 21 (não basta um JRE), porque o ClassRevive usa o javac para conferir os resultados. O [Eclipse Temurin 21](https://adoptium.net) funciona no Windows, no Linux e no macOS.

Baixe o zip da [versão mais recente](https://github.com/t1zzo/classrevive/releases/latest), descompacte em qualquer pasta e escolha:

**Desktop.** Abra `bin/classrevive-gui` (no Windows, dois cliques em `bin\classrevive-gui.bat`), solte um arquivo na janela e aperte **F5**.

**Linha de comando.**

```bash
bin/classrevive decompile app.jar --engines all
```

Isso cria uma pasta nova, `app-classrevive/`, com o código (`selection/sources/`), um projeto para IDE (`project/`) e um mapa de confiança para abrir no navegador (`report.html`). Pastas existentes nunca são sobrescritas.

**Agente de IA.** Com o Claude Code, por exemplo:

```bash
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

Depois peça: *"Descompile C:\samples\app.jar e me diga o que ele envia pela rede."* Outros clientes: [ClassRevive para agentes de IA](docs/mcp.md).

Para compilar do código-fonte, rode `./gradlew :cli:installDist` com o JDK 21; os executáveis ficam em `modules/cli/build/install/classrevive/bin/`.

## Para agentes de IA

`classrevive mcp` é um servidor [Model Context Protocol](https://modelcontextprotocol.io) com 16 ferramentas: descompilar, buscar, ler código e bytecode lado a lado, achar usos e chamadores, ver o que um programa alcança fora dele, renomear classes.

Uma delas resolve o problema de deixar um modelo reescrever código descompilado: código errado também pode ser bom de ler. `check_source` recebe a versão do modelo para uma classe, compila contra as outras classes originais do programa e compara cada método com o bytecode original:

```text
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

O agente corrige o método e tenta de novo até a resposta ser `PROVED`. Instalação, ferramentas e segurança: [docs/mcp.md](docs/mcp.md).

## O que ele abre

| Entrada | Observações |
|---|---|
| `.class`, `.jar` | Jars multi-release, jars com bibliotecas dentro, classes cujos nomes só diferem por maiúsculas |
| Uma pasta de classes | `build/classes`, `target/classes`, um jar descompactado: um programa só |
| `.war`, `.ear`, jars Spring Boot | As classes da própria aplicação, conferidas contra as bibliotecas que ela carrega |
| `.jmod`, imagens do jlink e do jpackage | Os módulos do programa, lidos do arquivo `lib/modules` da imagem |
| `.apk`, `.dex`, `.aab`, `.apks`, `.xapk`, `.apkm`, `.aar` | O código Dalvik é convertido com o dex2jar |
| `.zip`, `.tar`, `.tar.gz` | Com jars ou classes dentro |
| `.exe` e outros executáveis | Quando há um jar dentro (Launch4j, exe4j, JSmooth) |

`classrevive identify <arquivo>` diz o que é qualquer arquivo e se há Java nele. Detalhes: [entradas](docs/cli-reference.md#executables-bundles-and-android-inputs).

## Código ofuscado

O ClassRevive aponta as técnicas que vê e o ofuscador que elas indicam, com pontuação e motivos, e desfaz o que consegue antes de descompilar:

- **Pelo nome:** Skidfuscator, Aidsfuscator, Radon 2 e Zelix KlassMaster 27, quando o diagnóstico é seguro o bastante.
- **Pelo comportamento, seja qual for a ferramenta:** textos cifrados, números escondidos e chamadas de método escondidas atrás de `invokedynamic`. O decodificador é encontrado no programa e avaliado por um pequeno interpretador com limites, nunca pela JVM. [Como funciona e seus limites](docs/generic-deobfuscation.md).
- **Fluxo de controle:** métodos achatados, condições constantes e código morto. [Detalhes](docs/control-flow.md).
- **Nomes que Java não consegue escrever:** classes escondidas no pacote padrão, classes chamadas `if` ou `do`, métodos como `constructor-impl`. São renomeados no programa inteiro de uma vez, para que o código possa compilar. [Detalhes](docs/portable-names.md).
- **Nomes:** restaurados de um mapeamento ProGuard, R8 ou yGuard, se você tiver um; senão, deduzidos com `--infer-names` e marcados como palpites.

Toda classe reescrita passa pelo verificador da JVM sem ser inicializada. As quatro reversões por nome são as mais testadas; a genérica se recusa a agir sem evidência clara, então algumas entradas ficam como estavam.

## O resto

| Área | O que você tem |
|---|---|
| Aplicativo desktop | Uma só caixa que encontra classes, comandos e membros, explorador de classes com filtro de confiança, progresso ao vivo, marcas por método, comparação lado a lado entre descompiladores, usos, hierarquia de chamadas, busca enquanto você digita, quatro temas, português e inglês ([guia](docs/guia-iniciante.md#4-o-aplicativo-desktop)) |
| Melhor que um descompilador só | Arquivos e métodos de descompiladores diferentes combinados, erros de compilação corrigidos dentro dos métodos, cada mudança mantida só quando a evidência melhora ([como](ARCHITECTURE.md#selection-and-composition)) |
| Bibliotecas que faltam | Passe as suas com `--classpath`; senão, substitutas são deduzidas e o resultado avisa ([limites](docs/cli-reference.md#selection-evidence-and-limits)) |
| Diagnóstico | Pistas de reflexão, carga de classes e criptografia, impressão digital do compilador, bibliotecas conhecidas, triagem opcional de código nativo com o Ghidra ([diagnose](docs/cli-reference.md#diagnose)) |
| Relatórios | Texto, JSON com esquema estável e um mapa HTML num arquivo só ([formato](docs/reports.md)) |
| Quinto descompilador | JD-Core, de um jar que você fornece; usado só quando não é pior ([JD-Core](docs/jd-core.md)) |

## Benchmarks

O placar descompila bibliotecas reais de código aberto baixadas do Maven Central e conferidas por SHA-256. Nenhuma regra do ClassRevive foi ajustada nos dois conjuntos de validação (*holdout*). Medido em 28/12/2026 com o ClassRevive 1.0.0, com os quatro descompiladores e a seleção combinada, no Windows com o JDK 21:

| Conjunto | Bibliotecas | Compilam inteiras | Assinaturas | Corpos, biblioteca inteira | Corpos, com crédito por arquivo |
|---|---:|---:|---:|---:|---:|
| `holdout` | 3 | 3/3 | 2.372/2.375 (99,8%) | 1.752/1.765 (99,2%) | 1.752/1.765 (99,2%) |
| `holdout2` | 13 | 5/13 | 21.583/52.080 (41,4%) | 8.774/38.445 (22,8%) | 35.972/38.445 (93,5%) |

- **Compilam inteiras**: o código escolhido da biblioteca inteira compila com o javac contra as dependências que ela declara. No `holdout2`, 8 das 13 bibliotecas ainda ficam com 1 a 33 erros do javac.
- **Assinaturas**: classes, campos e métodos cuja estrutura bate com o original, contados nas classes que o javac gerou; uma biblioteca que não compila contribui pouco aqui.
- **Corpos, biblioteca inteira**: corpos de método idênticos ou equivalentes ao original depois de recompilados, contados só nas bibliotecas que compilam inteiras. O denominador é todo corpo de método do original.
- **Corpos, com crédito por arquivo**: o mesmo, mas cada arquivo de uma biblioteca que não compila também é compilado sozinho contra as classes originais, e os corpos dele contam quando esse arquivo compila. Isso mede quanto do código está certo arquivo por arquivo, não um programa que dá para recompilar.

O melhor descompilador sozinho, o Vineflower, chega a 31.408/38.445 (81,6%) nessa última medida, no `holdout2`.

Nenhum desses números mede comportamento, e eles não garantem nada sobre outras entradas, principalmente as ofuscadas.

Para reproduzir, numa cópia do repositório com o JDK 21:

```bash
./gradlew :cli:scoreboard -PscoreboardSet=holdout
./gradlew :cli:scoreboard -PscoreboardSet=holdout2
```

Cada execução grava `build/scoreboard/<conjunto>-<data-hora>/benchmark.md`. Os números por biblioteca, o conjunto `dev` e como ler cada coluna estão em [docs/benchmarks.md](docs/benchmarks.md) (em inglês).

## O que ele não faz

- **Não prova comportamento.** Bytecode igual é evidência forte, não prova de que o programa se comporta igual em todo lugar. Os resultados sempre dizem `NOT_VERIFIED` para comportamento.
- **Não traz de volta o que a compilação descartou:** comentários, formatação, muitas vezes os nomes das variáveis locais, e os nomes que um ofuscador removeu.
- **Não é antivírus nem sandbox.** Os processos auxiliares contêm falhas, não código hostil.
- **Não transforma código nativo em Java.** Programas compilados antecipadamente (GraalVM native-image) não guardam bytecode para recuperar.
- Classes feitas para Java 22 ou mais novo só são conferidas quando um JDK dessa versão também está instalado ([como ele é encontrado](docs/getting-started.md#java-22-and-newer)).

## Como funciona

```text
entrada ── lida como dados, nunca executada
  │
  ▼
normalizar ── dex2jar para Android · pastas de classes e bibliotecas · nomes portáveis
  │
  ▼
diagnosticar ── nomear a ofuscação; reverter o que é reconhecido ou provado
  │
  ▼
CFR · Vineflower · Procyon · JADX ── cada um no seu processo
  │
  ▼
javac ── assinaturas por classe · ida e volta por método
  │
  ▼
escolher ── ordenar · misturar arquivos · corrigir · combinar métodos · só o que não é pior
  │
  ▼
código + report.html / report.json + projeto para IDE
```

Cada etapa, e o que ela se recusa a fazer, está em [ARCHITECTURE.md](ARCHITECTURE.md).

## Segurança e uso responsável

O ClassRevive nunca executa o código que analisa: nenhuma classe analisada é inicializada e nenhum método dela é chamado. O bytecode é lido como dados, e alguns passes avaliam código constante puro num interpretador estático com limites. Depois que o bytecode é reescrito (por exemplo, pela reversão de um ofuscador), as classes reescritas são linkadas, nunca inicializadas, numa JVM auxiliar separada, para que o verificador da JVM as confira. Descompiladores, javac e as outras etapas pesadas rodam em JVMs auxiliares separadas, com limites de tempo, memória e saída. Isso é isolamento de falhas, **não uma sandbox do sistema operacional**: analise arquivos deliberadamente hostis dentro de uma máquina virtual.

Só analise software que você tem o direito de analisar: seu próprio código, código aberto, ou casos que a sua licença ou a lei permitem. Leia o [aviso legal](DISCLAIMER.md) (em inglês) antes de usar o ClassRevive em software de terceiros, e veja o [SECURITY.md](SECURITY.md) (em inglês) para relatar uma vulnerabilidade. Por favor, não anexe binários privados ou proprietários em issues públicas.

Os nomes de ofuscadores e produtos (Zelix KlassMaster, Allatori, DashO, Stringer, ProGuard, R8, Skidfuscator, Aidsfuscator e outros) pertencem aos seus donos. O ClassRevive não tem vínculo com nenhum deles, e a detecção é heurística.

## Documentação

- **Usar:** [Guia para iniciantes](docs/guia-iniciante.md) · [Getting started](docs/getting-started.md) · [Linha de comando](docs/cli-reference.md) · [Agentes de IA](docs/mcp.md) · [Relatórios](docs/reports.md)
- **Ofuscação:** [Detecção](docs/obfuscation-detection.md) · [Reversão genérica](docs/generic-deobfuscation.md) · [Fluxo de controle](docs/control-flow.md) · [Radon e yGuard](docs/radon-yguard.md) · [Zelix KlassMaster 27](docs/zelix-klassmaster.md) · [Nomes deduzidos](docs/inferred-names.md)
- **O projeto:** [Arquitetura](ARCHITECTURE.md) · [Situação](docs/status.md) · [Benchmarks](docs/benchmarks.md) · [Mudanças](CHANGELOG.md)
- **Experimental:** [API de passes](docs/pass-sdk.md) · [Sandbox](docs/sandbox.md) · [Protocolo de comportamento](docs/behavior-protocol.md)

## Contribuir

Relatos de bugs, fixtures e pull requests são bem-vindos; veja o [CONTRIBUTING.md](CONTRIBUTING.md) (em inglês). A verificação completa é `./gradlew test :cli:installDist :cli:distZip`. O relato de bug mais útil é um caso de falha reduzido a partir de código seu ou de licença aberta, com o [laboratório de falhas](docs/cli-reference.md#failure-lab).

## Licença

O ClassRevive é licenciado sob a [ClassRevive License 1.0](LICENSE) (em inglês): uso livre, inclusive comercial, modificação e redistribuição com crédito; forks não podem usar o nome nem a identidade visual do ClassRevive. A distribuição inclui CFR (MIT), Vineflower, Procyon e JADX (Apache-2.0), ASM (BSD-3-Clause), FlatLaf (Apache-2.0), RSyntaxTextArea (BSD-3-Clause), dex2jar (Apache-2.0) e outras bibliotecas, cada uma sob a sua licença; veja [NOTICE](NOTICE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) e [third-party-licenses/](third-party-licenses/). A engine opcional JD-Core não faz parte da distribuição: você fornece o jar dela (GPL-3.0), e ela roda na própria JVM; veja [docs/jd-core.md](docs/jd-core.md) (em inglês).
