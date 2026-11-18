# Third-party notices

Family Vault for Windows includes the work of others. Exact versions are pinned in
`gradle/libs.versions.toml`. None of these parts connects to the internet in this app.

The licence names below are as each project states them. They were written down while adding
the libraries and should be checked against each project before the app is given to anyone
outside the family.

## Bundled data

| What | From | Licence |
|---|---|---|
| `hin.traineddata` (Hindi recognition data, `core/src/main/resources/tessdata/`) | Tesseract project, `tessdata_fast` set, https://github.com/tesseract-ocr/tessdata_fast. Fetched once on 15 Nov 2026 and committed; SHA-256 `4c73ffc59d497c186b19d1e90f5d721d678ea6b2e277b719bee4e2af12271825` | Apache License 2.0 |
| `eng.traineddata` (English recognition data) | Inside the Tess4J library | Apache License 2.0 |

## Build files (Prompt 10)

| What | From | Licence |
|---|---|---|
| `app/src/packaging/windows/main.wxs` (the installer's WiX file, with Family Vault's uninstall step added) | OpenJDK 21 `jpackage`, `src/jdk.jpackage/windows/classes/jdk/jpackage/internal/resources/main.wxs`, fetched 18 Nov 2026 | GPL v2 with the Classpath Exception. Used only to build the installer. |

## Library added for grouping (Prompt 6)

| Library | Used for | Licence |
|---|---|---|
| ONNX Runtime (Microsoft), Java package with its Windows libraries | Running the word-meaning model the owner may add for grouping. Nothing is downloaded; it runs a model file the owner chose | MIT License |

## Library added for the duplicate finder (Prompt 5)

| Library | Used for | Licence |
|---|---|---|
| sqlite-jdbc (Xerial), with the SQLite engine | The duplicate finder's fingerprint cache | Apache License 2.0 (sqlite-jdbc); public domain (SQLite) |

## Libraries added for the reader (Prompt 3)

| Library | Used for | Licence |
|---|---|---|
| Apache Tika (core, Microsoft and mail parser modules) | Real file type; text of Word, RTF, web pages, mail | Apache License 2.0 |
| Apache POI | Slides; Word and Excel parts used by Tika; sample files for the checks | Apache License 2.0 |
| Apache PDFBox, FontBox | PDF pages, text layer, drawing pages, passwords | Apache License 2.0 |
| Tess4J, with the Tesseract engine | Text recognition | Apache License 2.0 |
| Lept4J, with the Leptonica library | Picture handling inside Tesseract | Apache License 2.0 (Lept4J); BSD 2-Clause (Leptonica) |
| TwelveMonkeys ImageIO (JPEG, TIFF, WebP) | Reading more kinds of pictures | BSD 3-Clause |
| metadata-extractor, XMP Core | EXIF rotation, date and resolution | Apache License 2.0; BSD 3-Clause (XMP Core) |
| jai-imageio-core | Needed by Tess4J | BSD 3-Clause |
| jsoup | Web pages (through Tika) | MIT |
| Apache James Mime4j | Mail (through Tika) | Apache License 2.0 |
| Apache Commons (IO, Codec, Compress, Collections, CSV, Lang, Math, Logging), XMLBeans, Log4j API | Needed by Tika and POI | Apache License 2.0 |
| Bouncy Castle | Signed mail and protected Office files (through Tika and POI) | MIT-style (Bouncy Castle Licence) |
| juniversalchardet | Character set of text files (through Tika) | Mozilla Public License 1.1 |
| JBoss VFS, JBoss Logging | Needed by Tess4J | Apache License 2.0 |
| SLF4J | Logging interface | MIT |

## Libraries from earlier steps

| Library | Used for | Licence |
|---|---|---|
| Kotlin standard library | The language | Apache License 2.0 |
| Ktor, Netty | The local web server (127.0.0.1 only) | Apache License 2.0 |
| kotlinx.serialization | JSON for the screens | Apache License 2.0 |
| Logback | The app's log file | EPL 1.0 / LGPL 2.1 |
| org.json | JSON in the code copied from the phone app | Public domain |
| JExcelApi | Old .xls files | LGPL 2.1 |
| kXML 2 | XML reading in the spreadsheet reader | BSD-style |
| JNA | Windows key protection (DPAPI); Tesseract | Apache License 2.0 / LGPL 2.1 |
| React, Vite, TypeScript | The screens | MIT (React, Vite); Apache License 2.0 (TypeScript) |

The code copied from the Family Vault phone app is the owner's own. When the Money module and
the icons are brought over, their credits (casparser, MIT; Material Icons, Apache License 2.0)
come with them.
