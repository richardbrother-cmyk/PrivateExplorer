# PrivateExplorer

Navegador para Android con contraseña de acceso y bóveda de descargas cifrada,
que permite elegir si los archivos se guardan en la memoria interna o en una
carpeta de la tarjeta SD.

## Instalar en la tablet

1. Descarga `release/PrivateExplorer-1.6.apk` en la tablet.
2. Ábrelo y permite "instalar aplicaciones desconocidas" cuando Android lo pida.
3. Al abrir la app, crea tu contraseña (mínimo 6 caracteres).

**No hay recuperación de contraseña.** Si la olvidas, los archivos de la bóveda
no se pueden abrir.

## Guardar en la tarjeta SD

Menú (⋮) → Ajustes → *Elegir carpeta* → en el selector abre el menú lateral,
elige la tarjeta SD, entra en la carpeta que quieras (o crea una) y confirma.
Los archivos quedan cifrados y con nombres aleatorios: fuera de la app no se
pueden abrir. Si reinstalas la app, vuelve a elegir la misma carpeta y se abrirá
con tu contraseña.

## Qué hace

- Pestañas, búsqueda, marcadores, video a pantalla completa. No guarda historial.
- Bloqueo al abrir y al volver de segundo plano; sin capturas de pantalla.
- Descargas desde enlaces, pulsación larga sobre imágenes, enlaces o videos, o
  Menú → *Descargar video de esta página* (solo videos con enlace directo, no
  streaming tipo YouTube).
- Bóveda con visor de fotos, video, audio y PDF; renombrar, mover entre interna
  y SD, exportar (descifrar) y eliminar.
- Reproductor: los videos de la bóveda se reproducen como lista (siguiente/
  anterior); en el menú ⋮ eliges *Reproducción automática*, *Aleatorio* y
  *Repetir* (no / este / todos).
- Selección múltiple: mantén pulsado un archivo (o Menú ⋮ → *Seleccionar
  varios*), marca los que quieras y usa *Exportar*, *Eliminar* o, en el menú ⋮,
  *Seleccionar todo* y *Mover*.
- Carpetas: Menú ⋮ → *Nueva carpeta*; para llenarla, selecciona archivos y
  pulsa *Mover a carpeta*. El nombre de la carpeta también va cifrado. Eliminar
  una carpeta no borra sus archivos: vuelven a la pantalla principal.
- *Importar de la galería*: cifra fotos y videos que ya tengas en la tablet y
  ofrece borrar los originales.

## Compilar

Requiere JDK 17+ y el SDK de Android (plataforma 35).

    ./gradlew testDebugUnitTest assembleRelease

El APK queda en `app/build/outputs/apk/release/`. Se firma con
`keystore/release.jks`, guardada en este repositorio para que las
actualizaciones se instalen encima sin perder la bóveda interna.

Cifrado: AES-256-GCM en streaming (Tink) con una clave maestra por bóveda,
envuelta con PBKDF2-HMAC-SHA256 (310 000 iteraciones) a partir de la contraseña.
Diseño completo en `docs/superpowers/specs/`.
