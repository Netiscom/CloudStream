# Contexto del Proyecto CloudStream Plugins

## Repositorio y Estructura
- **Carpeta del proyecto**: `C:\Proyectos\CloudStream Repo\`
- **Repositorio Git**: `C:\Proyectos\CloudStream Repo\cloudstream\`
- **Remote GitHub**: `https://github.com/Netiscom/CloudStream.git` (rama `main`)
- **Workflow CI/CD**: `.github/workflows/build.yml` compila los plugins (`.cs3`), genera `plugins.json` y los despliega automÃ¡ticamente en la rama `builds`.

---

## Plugins y Versiones Actuales (Actualizado: 2026-12-28)

| Plugin | MÃ³dulo | Dominio | VersiÃ³n Actual (`build.gradle.kts`) |
| :--- | :--- | :--- | :---: |
| **AresHd** | `cloudstream/AresHd/` | `https://areshd.com/` | **3** |
| **HomeCine** | `cloudstream/HomeCine/` | `https://www3.homecine.to/` | **4** |
| **Pelisflix** | `cloudstream/Pelisflix/` | `https://pelisflix.bio/` | **2** |
| **CineMitas** | `cloudstream/CineMitas/` | `https://cinemitas.org/` | **1** |
| **RePelisHD** | `cloudstream/RePelisHd/` | `https://repelis-hd.online/` | **1** |
| **HDFull** | `cloudstream/HDFull/` | `https://hdfull.lifestyle/` (configurable) | **4** |
| **Cinubo** | `cloudstream/Cinubo/` | `https://cinubo.com/` | **3** |

---

## Reglas Obligatorias para Futuras Actualizaciones

1. **Incrementar la versiÃ³n (`version = N`)**:
   - En CADA actualizaciÃ³n de cÃ³digo o correcciÃ³n de bugs en un plugin, **SIEMPRE incrementar el entero `version`** en su correspondiente `build.gradle.kts`.
   - Esto permite que la aplicaciÃ³n mÃ³vil / TV de CloudStream detecte automÃ¡ticamente la actualizaciÃ³n desde el repositorio de GitHub.

2. **Manejo de Enlaces y Evitar Error 2004 (`ERROR_CODE_BAD_STATUS_IO`)**:
   - **NUNCA** sobreescribir `referer` o `headers` del `ExtractorLink` con la `BASE_URL` del sitio web (ej. `areshd.com` o `pelisflix.bio`).
   - Usar siempre la funciÃ³n `createLabeledLink` para modificar Ãºnicamente la propiedad `name` del enlace manteniendo intactos `original.headers` y `original.referer`.
   - Si se inyecta `BASE_URL` como `Referer` hacia los CDNs de video (Doodstream, Voe, Fastream, StreamWish, Nupload, etc.), los CDNs rechazan la solicitud con **403 Forbidden**, causando el error 2004 en ExoPlayer.

3. **ResoluciÃ³n de Reproductores e Iframes**:
   - **AresHd**: Verificar `var url = ...`, `<iframe src="...">` y `location.href = ...`.
   - **HomeCine**: Extraer `data-src` / `data-lazy-src` en iframes con lazy-loading, filtrar trailers de YouTube y resolver iframes internos de pÃ¡ginas reproductoras.
   - **Pelisflix**: Convertir rutas relativas de las opciones de servidor (`/iframe/...` o `//nupload...`) a URLs absolutas (`absolutize`) antes de validar con `startsWith("http")`.
   - **CineMitas**: Solo contenido Castellano/EspaÃ±ol (`peliculas-castellano` y `series-castellano` con intersecciÃ³n `+` por gÃ©nero). BÃºsqueda vÃ­a `/wp-json/dooplay/search/` extrayendo `dtGonza.nonce` en Base64 (`script#live_search-js-extra`), porque `/?s=` tiene reto Cloudflare. Enlaces vÃ­a `POST wp-admin/admin-ajax.php` (`action=doo_player_ajax`) filtrando estrictamente `Castellano`/`EspaÃ±ol` y preservando mayÃºsculas de los IDs.
   - **HDFull**: CatÃ¡logo en `/peliculas`, `/series`, `/nuevo` y gÃ©neros con paginaciÃ³n `/page/N`; bÃºsqueda vÃ­a `POST /search-route` (`{host, locale, searchTerm}`). Metadatos por JSON-LD (`Movie`/`TVSeries`/`VideoObject`) y episodios en `/series/{slug}/temporada/{n}/episodio/{m}`. Enlaces directos MP4 del `<video>` oculto, `contentUrl` o `videoUrl` de `ModernPlayer` (sin sobrescribir headers/referer del extractor; usar `createLabeledLink`).
   - **RePelisHD**: `/explorar` SSR con filtros combinables (`ver`, `t`, `g`, `sort`, `v`, `von`/`bis`, `l`, `nov`), configurable vÃ­a `Plugin.openSettings` (`RePelisHdFilterPrefs`, audio `castellano` por defecto). Metadatos por JSON-LD (`Movie`/`TVSeries`/`VideoObject`) y enlaces/temporadas vÃ­a `POST https://playlatinsrc.co/api/embed-links` (`{type, id, token}`), manteniendo `headers`/`referer` intactos con `createLabeledLink`.

