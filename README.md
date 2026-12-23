# wdmedia

Servidor multimedia WebDAV para Android y Android TV: explora y reproduce
vídeo y audio de tu servidor WebDAV y de la biblioteca local, con reproductor
interno (Media3/ExoPlayer), reproductores externos, temporizador de apagado y
sincronización del índice local con Room.

Autor: Ángel

## Versión 1.1 — optimización

- Fuera dependencias instaladas sin uso en el código: Firebase AI, Firebase
  App Check, Retrofit, Moshi, interceptor de registro de OkHttp e iconos
  Compose (core y extended), junto con los plugins Google Services y Secrets
  que empaquetaban la clave de ejemplo.
- Release minificada con recorte de recursos y PNG comprimidos; APK `arm64-v8a` y `armeabi-v7a` y recursos en español e inglés.
- `allowBackup=false`: ajustes e historial ya no suben a la nube de Google.
- Firma de publicación con la clave de depuración automática cuando no hay
  clave de publicación en Actions, para poder instalar encima.
- GitHub Actions compila la APK release en cada cambio en `main` y la publica
  como descarga pública (`apk-latest`) además del artefacto.

Sin telemetría ni analítica: la aplicación solo se conecta a tu servidor
WebDAV y a los destinos que tú abras o configures.

## Compilación

GitHub Actions (`.github/workflows/android-apk.yml`) genera la APK release en
cada push a `main` y con el botón manual *Run workflow*.

## Versión 1.2 — Fire TV

- APK universal `arm64-v8a` + `armeabi-v7a`: muchos Fire TV Stick usan
  sistema de 32 bits y no aceptaban la APK solo arm64 de la 1.1.
- Manifiesto con leanback, banner de TV y pantalla táctil no requerida;
  navegación con mando D-pad en biblioteca y reproductor.
- Requiere Fire OS 6 o superior (Android 7.1 / API 24+).
- Instalar en Fire TV: activa «Apps de origen desconocido» para la app que
  uses para descargar (Downloader o similar), descarga la APK y ábrela;
  quedará en Tus aplicaciones.
