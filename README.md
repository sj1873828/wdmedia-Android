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
- Release minificada con recorte de recursos y PNG comprimidos; APK solo
  `arm64-v8a` y recursos en español e inglés.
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
