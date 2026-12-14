# Third-party software and artwork

Gingersnap’s [GPL-3.0-only license](../LICENSE) covers original work. Dependencies and adapted resources retain their own licenses. See [dependency versions](../app/build.gradle) and [bundled notices](../app/src/main/assets/licenses/).

| Component | Terms and source |
| --- | --- |
| AndroidX, Material Components, Kotlin runtime and related Android libraries | Apache-2.0. See the [Apache license text](../app/src/main/assets/licenses/material-symbols-LICENSE.txt) and individual artifact notices. |
| [Netty](https://github.com/netty/netty/tree/netty-4.2.19.Final) | Apache-2.0 with [notices for incorporated code](../app/src/main/assets/licenses/netty-NOTICE.txt). |
| [Bouncy Castle](https://www.bouncycastle.org/about/license/) | Bouncy Castle license. See `META-INF/LICENSE.md` in the APK. |
| [Brotli decoder](https://github.com/google/brotli) | [MIT](../app/src/main/assets/licenses/brotli-LICENSE.txt) |
| [CommonMark Java](https://github.com/commonmark/commonmark-java) with table and task list extensions | [BSD-2-Clause](../app/src/main/assets/licenses/commonmark-LICENSE.txt) |
| [RE2/J 1.8](https://github.com/google/re2j/tree/re2j-1.8) by Google and contributors, used for linear-time matching in Intruder extractors (`com.google.re2j:re2j:1.8`) | [BSD-3-Clause](../app/src/main/assets/licenses/re2j-LICENSE.txt) |
| [Android core library desugaring](https://github.com/google/desugar_jdk_libs) | [GPLv2 with Classpath Exception and BSD-3-Clause configuration](../app/src/main/assets/licenses/desugar-LICENSE.txt) |
| Material Symbols | [Apache-2.0 and adaptations](#material-symbols) |
| Interface and editor fonts | [SIL Open Font License 1.1 and sources](#google-fonts) |
| HTTP syntax colors adapted from [highlight.js GitHub themes](#syntax-colors) | [BSD-3-Clause](../app/src/main/assets/licenses/highlightjs-LICENSE.txt) |

## Material Symbols

[Material Symbols Rounded](https://fonts.google.com/icons) © Google LLC. [Apache License 2.0](../app/src/main/assets/licenses/material-symbols-LICENSE.txt).

The [Android vectors](../app/src/main/res/drawable/) come from [Google’s icon repository](https://github.com/google/material-design-icons/tree/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7) at revision `10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7`. Each XML file identifies the source SVG. The icons use weight 400, grade 0, optical size 24 and no fill.

SVG path data is preserved in Android VectorDrawable resources. Viewport origins
are translated to Android coordinates. Colors are supplied by the application
theme. The browser tab counter adapts the tab glyph by removing its inner panel,
retaining the original outer outline to keep the count legible.
Directional navigation and send symbols support automatic RTL mirroring.

Website favicons remain content provided by their respective websites.

## Google Fonts

Gingersnap bundles six unmodified families from [Google Fonts](https://github.com/google/fonts/tree/main/ofl). The app loads them locally. Each family’s SIL Open Font License 1.1 is included in the [APK assets](../app/src/main/assets/licenses/).

The fonts were downloaded on 2026-10-26. IBM Plex Mono Medium and Bold were added on 2026-10-27.

| Family | Upstream directory | [Bundled files](../app/src/main/res/font/) (upstream names) |
| --- | --- | --- |
| Roboto | [roboto](https://github.com/google/fonts/tree/main/ofl/roboto) | `roboto.ttf` (`Roboto[wdth,wght].ttf`) |
| Inter | [inter](https://github.com/google/fonts/tree/main/ofl/inter) | `inter.ttf` (`Inter[opsz,wght].ttf`) |
| Manrope | [manrope](https://github.com/google/fonts/tree/main/ofl/manrope) | `manrope.ttf` (`Manrope[wght].ttf`) |
| Roboto Mono | [robotomono](https://github.com/google/fonts/tree/main/ofl/robotomono) | `robotomono.ttf` (`RobotoMono[wght].ttf`) |
| JetBrains Mono | [jetbrainsmono](https://github.com/google/fonts/tree/main/ofl/jetbrainsmono) | `jetbrainsmono.ttf` (`JetBrainsMono[wght].ttf`) |
| IBM Plex Mono | [ibmplexmono](https://github.com/google/fonts/tree/main/ofl/ibmplexmono) | `ibmplexmono.ttf`, `ibmplexmono_medium.ttf`, `ibmplexmono_bold.ttf` (`IBMPlexMono-Regular.ttf`, `IBMPlexMono-Medium.ttf`, `IBMPlexMono-Bold.ttf`) |

## Syntax colors

Gingersnap’s [native Java renderer](../app/src/main/java/io/frankheat/gingersnap/HttpTheme.java) adapts the [GitHub](https://github.com/highlightjs/highlight.js/blob/11.11.1/src/styles/github.css) and [GitHub Dark](https://github.com/highlightjs/highlight.js/blob/11.11.1/src/styles/github-dark.css) palettes from highlight.js 11.11.1. The themes are by github.com and maintained by @Hirse. The app includes the [BSD-3-Clause license](../app/src/main/assets/licenses/highlightjs-LICENSE.txt) and uses no highlight.js runtime.

## Dependency reports

To inspect runtime and desugaring dependencies, run these commands from the project root.

```sh
./gradlew :app:dependencies --configuration releaseRuntimeClasspath
./gradlew :app:dependencies --configuration coreLibraryDesugaring
```
