# AresHd — CloudStream plugin

Plugin de CloudStream para [areshd.com](https://areshd.com): películas y series en
español (latino, castellano y subtitulado).

## Proveedor

- `AresHdProvider` (`com.areshd`): `MainAPI` con página principal (Películas, Series y 12
  géneros), búsqueda y carga de enlaces multi-servidor.
- Los datos de Next.js se extraen de `__NEXT_DATA__` y se parsean con `org.json`.
- Los enlaces se resuelven vía `player.php` y `loadExtractor`; se etiqueta cada enlace con
  idioma y calidad.

## Compilar

Requiere JDK 21 (AGP 8.7.3) y el Android SDK.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\openjdk\jdk-21.0.8'
.\gradlew.bat make
```

El `.cs3` resultante queda en `AresHd/build/`.

## Distribución

El workflow `.github/workflows/build.yml` compila en cada push a `master`/`main` y publica
el `.cs3`, `plugins.json` y `manifest.json` en la rama `builds`.

Para instalar en CloudStream, usa la URL del repositorio:

```
https://raw.githubusercontent.com/Netiscom/CloudStream/builds/manifest.json
```

Las versiones nuevas de CloudStream requieren el `manifest.json`; las antiguas pueden seguir
usando `.../builds/plugins.json` directamente.

> El primer push debe incluir las ramas `main` y `builds` (esta última ya viene sembrada
> con `AresHd.cs3` y `plugins.json`); el workflow necesita que `builds` exista en el remoto.
