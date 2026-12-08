# Pelisflix (CloudStream) - Contexto / Plan

## Objetivo
Añadir/mantener el canal `pelisflix.bio` en CloudStream.
- URL base: `https://pelisflix.bio/`
- Ficha de prueba: `https://pelisflix.bio/pelicula/man-of-war/#reproductor`
- Idioma: `es` (castellano y subtitulado)

## Repo / workspace
- Repo bueno (git): `C:\Proyectos\CloudStream Repo\cloudstream\` -> `origin https://github.com/Netiscom/CloudStream.git` (rama `main`).
- `C:\Proyectos\CloudStream Repo\` (padre) NO es repo git; solo contenedor.
- Otro repo distinto (viejo, no usado aquí): `https://github.com/Netiscom/cloudstream-repo` (AresHD, último push 2026-11-25). Se puede borrar si no está configurado en CloudStream.

## Estado actual (2026-12-08)
- Módulo: `cloudstream/Pelisflix/`
- Archivos clave:
  - `cloudstream/Pelisflix/src/main/kotlin/com/pelisflix/PelisflixProvider.kt`
  - `cloudstream/Pelisflix/src/main/kotlin/com/pelisflix/PelisflixPlugin.kt` (registra `PelisflixProvider()`)
  - `cloudstream/Pelisflix/build.gradle.kts` (`namespace = "com.pelisflix"`, `lang=es`, `Movie,TvSeries`, v1)
  - `cloudstream/Pelisflix/src/main/AndroidManifest.xml`
- Último build OK: `cloudstream/Pelisflix/build/Pelisflix.cs3` (26048 bytes, 2026-12-08 21:12 local).
- Commit/push realizado: `fc8052b Add Pelisflix implementation context notes` en `origin/main`.
- `cloudstream/gradle.properties` tiene un cambio LOCAL NO COMMITEADO (ver Build).

## Alcance confirmado (home)
Se mantienen estas secciones en `mainPage` (`PelisflixProvider.kt`):
- Películas -> `https://pelisflix.bio/peliculas/`
- Series -> `https://pelisflix.bio/series/`
- Ciencia ficción -> `https://pelisflix.bio/genero/ciencia-ficcion/`
- Acción -> `https://pelisflix.bio/genero/accion/`
- Fantasía -> `https://pelisflix.bio/genero/fantasia/`
- Populares -> `https://pelisflix.bio/peliculas/?orden=popular`

No añadir Anime al home salvo nueva petición.

## Análisis del sitio
- Listados (`/peliculas/`, `/series/`, géneros): `article.card` (24 por página), paginación `nav.pagination a[href]` con `/page/N/`.
- Ficha película (`/pelicula/<slug>/`): `h1`, `.metadata` (rating/año/duración), sinopsis (`p.description` / `#tab-about`), poster.
- Reproductor: `select#player-source option[data-language]` (`value`=URL servidor, `data-language`: `1`=Castellano, `2`=Subtitulado). También iframe `#player-frame`.
  - Ejemplo Man of War: nupload `watch/...` y `nupload.my/iframe/?url=https%3A%2F%2Fvoe.sx%2Fe%2F...`
- Similares: pestaña `#tab-related` con `article.card` enlazando a otras fichas.

## Similares en CloudStream (implementado)
- CloudStream soporta recomendaciones nativas: `LoadResponse.recommendations: List<SearchResponse>?`.
- `parseRelated(doc)` (~`PelisflixProvider.kt:262`): lee `#tab-related` y parsea con `parseCards()`.
- `loadMovie(...)` / `loadSeries(...)` (~188-256): asignan `this.recommendations = recommendations`.
- No se requiere API adicional.

## Resolución de enlaces (implementado)
- `loadLinks()` lee servidores con `readServers()` y resuelve en paralelo (`amap`) con timeout por servidor (`EXTRACT_TIMEOUT_MS=18s`).
- `nupload.my/iframe/?url=<dest>`: extrae `url` y delega a `loadExtractor()` (ej. VOE) etiquetando idioma.
- `nupload.my/watch/<id>`: descarga página, decodifica base+token (obfuscación JS) para construir HLS master, devuelve `ExtractorLink` M3U8.
- `LabeledLink` añade etiqueta `Nombre · Castellano/Subtitulado`.

## Build (problema local corregido)
- Falla con JDK 8 (AGP/plugin requiere 11+) y con Android Studio JBR 25 (Kotlin 2.0.21 no parsea `25.0.4`).
- Fix local (NO commitear): en `cloudstream/gradle.properties` se añadió `org.gradle.java.home=C:/Program Files/Android/openjdk/jdk-21.0.8`.
- Compilar: `.\gradlew.bat :Pelisflix:make` (o `:Pelisflix:clean :Pelisflix:make`) desde `cloudstream/`.

## Prueba LAN (TV)
- Servidor HTTP local: `python -m http.server 8000 --bind 0.0.0.0` desde `cloudstream/Pelisflix/build` (puede requerir reinicio).
- IP LAN actual: `192.168.0.51` (antes 192.168.0.21).
- URL para CloudStream (repo.json): `http://192.168.0.51:8000/repo.json`
- `repo.json` local incluye **AresHd + Pelisflix** (se copió `AresHd.cs3` a la carpeta servida). También hay `manifest.json`/`plugins.json`.
- Si la TV no conecta, abrir puerto 8000 en firewall de Windows.

## Pendiente / próximos pasos
1. [ ] Probar en CloudStream/TV:
   - Home carga Películas/Series y los 4 géneros/populares.
   - Búsqueda devuelve resultados.
   - Ficha `https://pelisflix.bio/pelicula/man-of-war` carga metadata + enlaces reproducibles.
   - Similares aparecen en la ficha (recommendations).
2. [ ] Si falla un servidor concreto, revisar `resolveNuploadHls()`/decodificación y logs; mantener timeout por servidor.
3. [ ] Decidir si se commitea `gradle.properties` (recomendado NO; es ruta local). Alternativa: configurar JAVA_HOME en entorno.
4. [ ] Cuando se valide, publicar/release según flujo del repo (builds/plugins.json/manifest).

## Notas rápidas
- Selectores clave: `article.card`, `#player-source option[data-language]`, `#tab-related`, `script#pelisflix-current-item`, `p.description`.
- `loadLinks` etiqueta idioma por `data-language` (`1` Castellano, `2` Subtitulado).