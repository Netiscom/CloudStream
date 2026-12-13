# CloudStream plugins — AresHd, Pelisflix y HomeCine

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
  Películas, Series, géneros y búsqueda parseados con Jsoup.
- Detalle con sinopsis, año, duración, rating, géneros, reparto y episodios por temporada.
- `loadLinks` extrae todos los servidores del reproductor en paralelo (`amap`), con etiqueta
  de idioma/calidad y timeout de 20 s por servidor.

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

Los `.cs3` resultantes quedan en `AresHd/build/`, `Pelisflix/build/` y `HomeCine/build/`.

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
