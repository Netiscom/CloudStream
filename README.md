# CloudStream plugins — AresHd, Pelisflix, HomeCine, CineMitas, RePelisHD y HDFull

Plugins de CloudStream con películas y series en español (latino, castellano y
subtitulado).

## Proveedores

### AresHd

- `AresHdProvider` (`com.areshd`) para [areshd.com](https://areshd.com): `MainAPI` con página
  principal (Películas, Series y 12 géneros), búsqueda y carga de enlaces multi-servidor.
- Los datos de Next.js se extraen de `__NEXT_DATA__` y se parsean con `org.json`.
- Los enlaces se resuelven vía `player.php` y `loadExtractor`; se etiqueta cada enlace con
  idioma y calidad.

### Pelisflix

- `PelisflixProvider` (`com.pelisflix`) para pelisflix.bio: página principal, búsqueda y
  detalle con temporadas/episodios.
- Los servidores se resuelven en paralelo con timeout por servidor.

### HomeCine

- `HomeCineProvider` (`com.homecine`) para [homecine.to](https://www3.homecine.to):
  Películas, Series, todos los géneros separados por películas y series, y películas por
  año, más búsqueda, parseados con Jsoup.
- Detalle con sinopsis, año, duración, rating, géneros, reparto y episodios por temporada.
- `loadLinks` extrae todos los servidores del reproductor en paralelo (`amap`), con etiqueta de idioma/calidad y timeout de 20 s por servidor.

### CineMitas

- `CineMitasProvider` (`com.cinemitas`) para [cinemitas.org](https://cinemitas.org):
  **solo Castellano** (`peliculas-castellano` y `series-castellano`) con todos los géneros
  separados por películas y series mediante intersección `+`.
- Búsqueda vía API REST de DooPlay (`/wp-json/dooplay/search/`) decodificando el nonce de
  `script#live_search-js-extra` (evita el reto Cloudflare en `/?s=`).
- `loadLinks` consulta `doo_player_ajax` en paralelo (`amap`), filtra estrictamente
  `Castellano`/`Español` (excluyendo Latino y Subtitulado) y respeta headers/referer del
  extractor.

### RePelisHD

- `RePelisHdProvider` (`com.repelishd`) para [repelis-hd.online](https://repelis-hd.online):
  catálogo `/explorar` con **Castellano por defecto**, orden, valoración mínima, novedades,
  cine español, `En cines`, `Lo más visto`, `Series`, 26 géneros y décadas/años.
- Botón de **Ajustes** (`Plugin.openSettings` → `RePelisHdFilterPrefs`) con filtros
  combinables persistentes: audio (`Castellano`/`Latino`/`Subtitulado`/`Todos`), orden,
  valoración mínima, rango de años y país.
- Metadatos vía JSON-LD y enlaces/episodios vía `POST playlatinsrc.co/api/embed-links` en
  paralelo (`amap`, timeout 20 s).

### HDFull

- `HdFullProvider` (`com.hdfull`) para [hdfull.lifestyle](https://hdfull.lifestyle): catálogo de
  Películas, Series, Novedades, 24 géneros de películas y 24 de series con paginación
  `/page/N`.
- Búsqueda vía `POST /search-route` (`{host, locale, searchTerm}`) y metadatos por JSON-LD
  (`Movie`/`TVSeries`/`VideoObject`). Temporal-episodio desde las páginas
  `/{tipo}/{slug}/temporada/{n}/episodio/{m}`.
- Enlaces directos MP4 extraídos del `<video>` oculto, JSON-LD `contentUrl` o `videoUrl`
  del reproductor `ModernPlayer`, respetando `headers`/`referer` con `createLabeledLink`.

## Compilar

Requiere JDK 21 (AGP 8.7.3), el Android SDK y Gradle 8.12. Si el JDK por defecto de tu
equipo es incompatible (por ejemplo JBR 25), indícalo por entorno:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\openjdk\jdk-21.0.8'
.\gradlew.bat make
```

O de forma permanente, sin tocar el repo, en `~/.gradle/gradle.properties`:

```properties
org.gradle.java.home=C:/Program Files/Android/openjdk/jdk-21.0.8
```

Los `.cs3` resultantes quedan en `AresHd/build/`, `Pelisflix/build/`, `HomeCine/build/`,
`CineMitas/build/`, `RePelisHd/build/` y `HDFull/build/`.

## Distribución

El workflow `.github/workflows/build.yml` compila en cada push a `master`/`main` y publica
el `.cs3`, `plugins.json` y `manifest.json` en la rama `builds`.

Para instalar en CloudStream, usa la URL del repositorio:

```
https://github.com/Netiscom/CloudStream/raw/builds/manifest.json
```

GitHub redirige esa URL corta a `raw.githubusercontent.com`, así que sirve igual y es más
fácil de escribir. La forma larga equivalente es:

```
https://raw.githubusercontent.com/Netiscom/CloudStream/builds/manifest.json
```

Las versiones nuevas de CloudStream requieren el `manifest.json`; las antiguas pueden seguir
usando `.../builds/plugins.json` directamente.

> El primer push debe incluir las ramas `main` y `builds` (esta última ya viene sembrada
> con los artefactos); el workflow necesita que `builds` exista en el remoto.

## Si tu ISP bloquea los sitios

Algunos proveedores de internet bloquean los dominios de los sitios (`areshd.com`,
`pelisflix.bio`, `homecine.to`) y de los servidores de video. El síntoma típico es que el
navegador no abre la web, se queda cargando o da error de conexión, y en CloudStream el
proveedor no devuelve resultados o los enlaces fallan aunque el resto de la app funcione.

La solución más simple es usar la app oficial y gratuita de Cloudflare, **1.1.1.1 con WARP**,
que cifra y enruta el tráfico para que el ISP no pueda filtrarlo por dominio:

- **Android / iOS**: instala `1.1.1.1: Faster Internet` desde Play Store o App Store
  (autor: Cloudflare).
- **Windows / macOS / Linux**: descárgala en <https://1.1.1.1/> o <https://one.one.one.one/>.

Pasos:

1. Abre la app y activa el interruptor principal.
2. Elige el modo **WARP** (no solo "1.1.1.1"), que es el que evita el bloqueo; el modo
   "1.1.1.1" solo cambia el DNS y sirve cuando el bloqueo es únicamente por DNS.
3. Comprueba que la app indique "Conectado" y abre el sitio en el navegador del dispositivo.
4. Vuelve a CloudStream y recarga el proveedor; no hace falta cambiar nada en el plugin.

Notas:

- WARP puede reducir algo la velocidad; desactívalo cuando no lo necesites.
- En Android conviene activarlo también si usas datos móviles, porque el bloqueo suele
  aplicarse tanto en wifi como en la red móvil.
- Si el bloqueo afecta solo a los servidores de video, WARP también los cubre porque cifra
  todo el tráfico de la app.
- Estas apps no sustituyen al plugin: si el sitio cambia de dominio, el proveedor tendrá que
  actualizarse igualmente.
