# Pelisflix (CloudStream) - Contexto / Plan

## Objetivo
Añadir/mantener el canal `pelisflix.bio` en CloudStream.
- URL base: `https://pelisflix.bio/`
- Ficha de prueba: `https://pelisflix.bio/pelicula/man-of-war/#reproductor`
- Idioma: `es` (castellano y subtitulado)

## Estado actual (2026-12-08)
- Módulo: `cloudstream/Pelisflix/`
- Archivos clave:
  - `cloudstream/Pelisflix/src/main/kotlin/com/pelisflix/PelisflixProvider.kt`
  - `cloudstream/Pelisflix/src/main/kotlin/com/pelisflix/PelisflixPlugin.kt` (registra `PelisflixProvider()`)
  - `cloudstream/Pelisflix/build.gradle.kts` (`namespace = "com.pelisflix"`, `lang=es`, `Movie,TvSeries`, v1)
  - `cloudstream/Pelisflix/src/main/AndroidManifest.xml`
- Build previo existente: `cloudstream/Pelisflix/build/Pelisflix.cs3`
- Workspace NO es repo git (no hay historial de commits).

## Decisión de alcance (confirmada)
En la página principal se mantienen estas secciones (ya configuradas en `mainPage`):
- Películas -> `https://pelisflix.bio/peliculas/`
- Series -> `https://pelisflix.bio/series/`
- Ciencia ficción -> `https://pelisflix.bio/genero/ciencia-ficcion/`
- Acción -> `https://pelisflix.bio/genero/accion/`
- Fantasía -> `https://pelisflix.bio/genero/fantasia/`
- Populares -> `https://pelisflix.bio/peliculas/?orden=popular`

(No quitar los 4 géneros/populares; el usuario lo pidió explícitamente.)

## Análisis del sitio
- Listados (`/peliculas/`, `/series/`, géneros): tarjetas `article.card` (24 por página), paginación `nav.pagination a[href]` con `/page/N/`.
- Ficha película (`/pelicula/<slug>/`): `h1` (título), `.metadata` (rating/año/duración), sinopsis (`p.description` / `#tab-about`), poster.
- Reproductor: `select#player-source option[data-language]` con `value` (servidor) y `data-language` (`1`=Castellano, `2`=Subtitulado). También iframe `#player-frame`.
  - Ejemplo Man of War: opciones nupload `watch/...` y `nupload.my/iframe/?url=https%3A%2F%2Fvoe.sx%2Fe%2F...`
- Similares: pestaña `#tab-related` con `article.card` enlazando a otras fichas (`/pelicula/...`, etc.).

## Similares en CloudStream (cómo se implementa)
- CloudStream soporta recomendaciones nativas en el detalle mediante `LoadResponse.recommendations: List<SearchResponse>?`.
- Implementado en `PelisflixProvider.kt`:
  - `parseRelated(doc)` (aprox. línea 262): selecciona `#tab-related` y parsea con `parseCards()` -> `List<SearchResponse>`.
  - `loadMovie(...)` / `loadSeries(...)` (aprox. 188-256): asignan `this.recommendations = recommendations`.
- No se requiere API adicional: basta con devolver `SearchResponse` válidos (url/título/poster/tipo) extraídos de la pestaña.

## Resolución de enlaces (ya implementado)
- `loadLinks()` lee servidores con `readServers()` y los resuelve en paralelo (`amap`) con timeout por servidor (`EXTRACT_TIMEOUT_MS=18s`).
- `nupload.my/iframe/?url=<dest>`: extrae `url` y delega a `loadExtractor()` (ej. VOE) etiquetando idioma.
- `nupload.my/watch/<id>`: descarga la página, decodifica base+token (obfuscación JS) para construir HLS master, y devuelve `ExtractorLink` M3U8 con headers/referer.
- `LabeledLink` añade etiqueta `Nombre · Castellano/Subtitulado`.

## Pendiente / próximos pasos
1. [ ] Confirmar que `mainPage` queda exactamente con las 6 secciones acordadas (actualmente ya coincide).
2. [ ] Compilar el módulo: `.\gradlew.bat :Pelisflix:make` (o tarea equivalente del proyecto) desde `cloudstream/`.
3. [ ] Probar en CloudStream:
   - Home carga Películas/Series y los 4 géneros/populares.
   - Búsqueda devuelve resultados.
   - Ficha `https://pelisflix.bio/pelicula/man-of-war` carga metadata + enlaces reproducibles.
   - Pestaña/similares aparecen en la ficha (recommendations).
4. [ ] Si falla un servidor concreto, revisar `resolveNuploadHls()`/decodificación y logs; mantener timeout por servidor.
5. [ ] Si el build lo requiere, verificar que `settings.gradle.kts` incluya `Pelisflix` (auto-incluye dirs con `build.gradle.kts`).

## Notas rápidas
- Selectores clave: `article.card`, `#player-source option[data-language]`, `#tab-related`, `script#pelisflix-current-item`, `p.description`.
- No añadir `Anime` al home salvo nueva petición (solo se pidieron Películas/Series + esos 4 accesos).
