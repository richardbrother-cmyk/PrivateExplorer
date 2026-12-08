# PrivateExplorer — diseño

Fecha: 2026-12-08

## Qué es y por qué

Un navegador para tablet Android, al estilo de Aloha, de uso personal:
pide contraseña al abrir y guarda lo que se descarga en una bóveda
cifrada que solo se ve desde la app. La diferencia frente a Aloha, y la
razón de hacerlo, es poder **elegir dónde vive la bóveda: memoria
interna o tarjeta SD**, para no llenar la memoria de la tablet.

Lo decidido por el dueño: navegador + descargas privadas + contraseña
de acceso + elección interna/SD + **archivos cifrados** (no solo
ocultos). Todo lo demás en este documento es propuesta mía.

## Objetivos

- Navegar con pestañas, barra de direcciones/búsqueda y marcadores.
- Bloqueo con contraseña al abrir y al volver de segundo plano.
- Descargar archivos directamente a la bóveda, cifrados desde el primer
  byte (nunca pasan en claro por el almacenamiento).
- Elegir destino de las descargas: memoria interna o una carpeta de la
  tarjeta SD, y poder mover archivos entre ambas.
- Ver dentro de la app fotos, video, audio y PDF sin descifrarlos a
  disco.
- Interfaz en español.

## Fuera de alcance (v1)

- VPN, bloqueador de anuncios, modo incógnito aparte, sincronización.
- Descarga de video en streaming segmentado (HLS/DASH) o con DRM. Sí se
  descargan archivos enlazados y videos/imagenes con URL directa.
- Pausar/reanudar descargas (solo reintentar).
- Huella/biometría, recuperación de contraseña, publicación en Play
  Store.

## Lo que NO debe pasar

- Que un archivo de la bóveda sea legible sacando la SD y abriéndola en
  otro equipo, o que su nombre real se vea.
- Que desinstalar/reinstalar la app deje inservible la bóveda de la SD:
  con la contraseña correcta debe poder abrirse de nuevo.
- Que los archivos aparezcan en la galería o en "Recientes" del sistema.
- Que una contraseña olvidada sea recuperable por alguien más. (Efecto
  aceptado: si se olvida, los archivos se pierden.)

## Enfoques considerados

**Motor del navegador**

1. *Kotlin nativo + WebView del sistema* — **elegido.** APK pequeño
   (pocos MB), se actualiza con Android, control total de descargas.
2. *GeckoView (motor de Firefox)* — más independiente del sistema, pero
   APK de 60–80 MB y descargas más complejas. No aporta a lo pedido.
3. *Flutter / React Native* — sin ventaja aquí; peor acceso a SD y al
   cifrado en streaming.

**Cifrado de archivos**

1. *Tink Streaming AEAD (AES-256-GCM-HKDF por segmentos)* — **elegido.**
   Biblioteca auditada de Google, cifra en streaming y permite leer
   desde cualquier punto (imprescindible para adelantar un video).
2. *Formato propio por bloques AES-GCM* — mismas propiedades, pero
   criptografía hecha a mano: riesgo innecesario.
3. *Jetpack Security EncryptedFile* — obsoleta, sin acceso aleatorio y
   con la clave atada al dispositivo: la SD no sobreviviría a una
   reinstalación.

**Dónde escribir en la SD**

1. *Carpeta elegida con el selector del sistema (SAF)* — **elegido.**
   Sobrevive a desinstalar la app y no requiere permisos amplios.
2. *Carpeta propia de la app en la SD (`Android/data/...`)* — más
   simple, pero Android la borra al desinstalar.
3. *Permiso "todos los archivos"* — excesivo e innecesario.

## Diseño

### Plataforma

Kotlin, una sola app, vistas clásicas de Android (Material 3),
`minSdk 26` (Android 8), `targetSdk` actual. Dependencias: AndroidX,
Material, Tink, Media3 (ExoPlayer), OkHttp.

### Contraseña y claves

- Primer arranque: crear contraseña (mínimo 6 caracteres, se pide dos
  veces, con aviso claro de que no hay recuperación).
- Cada bóveda (interna y SD) tiene una **clave maestra** aleatoria de
  256 bits. Se guarda envuelta con AES-GCM por una clave derivada de la
  contraseña (PBKDF2-HMAC-SHA256, sal aleatoria, ≥300 000 iteraciones)
  en un archivo de cabecera `vault.hdr` **dentro de la propia carpeta de
  la bóveda**. Así la bóveda de la SD es autocontenida.
- Desbloquear = derivar la clave y abrir la cabecera; no se guarda la
  contraseña ni un hash aparte. Intentos fallidos con espera creciente.
- La clave maestra vive solo en memoria y se borra al bloquear.
- Cambiar contraseña re-envuelve las claves maestras (no recifra
  archivos).
- Si se elige una carpeta de SD que ya tiene `vault.hdr` (p. ej. tras
  reinstalar), se intenta con la contraseña actual; si no abre, se pide
  la contraseña de esa bóveda.
- Bloqueo automático al pasar a segundo plano; `FLAG_SECURE` en todas
  las pantallas (sin capturas ni vista previa en Recientes).

### Bóveda y formato de archivo

- Interna: almacenamiento privado de la app. SD: carpeta elegida por
  SAF (permiso persistente). Una interfaz común `VaultStorage` con dos
  implementaciones (File / DocumentFile).
- Cada archivo se guarda con nombre aleatorio (`<uuid>.pxe`). Contenido:
  flujo Tink cuyo primer tramo es un pequeño bloque de metadatos (nombre
  original, tipo MIME, tamaño, fecha, URL de origen) seguido de los
  datos. No hay base de datos: la lista se reconstruye leyendo las
  cabeceras, de modo que la carpeta es portable.
- Miniaturas: cifradas igual, en caché privada interna.
- La SD puede no estar: se muestra la bóveda interna y un aviso.

### Navegador

- Pestañas (lista con miniatura), barra de dirección/búsqueda
  (buscador configurable, DuckDuckGo por defecto), atrás/adelante/
  recargar, pantalla completa para video, marcadores.
- No se guarda historial. Cookies se conservan (para mantener sesiones)
  con opción "borrar datos de navegación" y "borrar al salir".
- Marcadores y ajustes sensibles se guardan cifrados en la bóveda
  interna.

### Descargas

- Se interceptan con `DownloadListener` y con pulsación larga sobre
  enlaces, imágenes y videos ("Descargar a la bóveda").
- Descargador propio con OkHttp, reutilizando cookies, user-agent y
  referer de la página; escribe directamente al flujo cifrado en el
  destino elegido.
- Servicio en primer plano con notificación de progreso que **no
  muestra el nombre del archivo**.
- Enlaces `data:` soportados; `blob:` en la medida de lo posible.
- Ajuste "Guardar descargas en": Interna / Tarjeta SD (carpeta…).

### Visor de la bóveda

- Lista/cuadrícula con miniaturas, orden y búsqueda por nombre;
  filtro por ubicación (interna/SD).
- Imágenes con zoom; video y audio con Media3 mediante un `DataSource`
  que descifra al vuelo con acceso aleatorio; PDF con `PdfRenderer`
  sobre un descriptor proxy (sin copia en claro).
- Acciones: renombrar, eliminar, mover a interna/SD, **exportar**
  (descifrar a una carpeta elegida, con advertencia) e **importar**
  archivos existentes a la bóveda.

### Entrega

- El APK se compila en esta sesión y se entrega para instalarlo
  manualmente en la tablet (activando "instalar apps desconocidas").
- Firma: una clave fija para que las versiones futuras se instalen
  encima sin perder la bóveda interna. **Pendiente de decisión del
  dueño:** dónde guardar esa clave (ver abajo).

### Pruebas

- Pruebas unitarias del cifrado y del formato (ida y vuelta, lectura
  aleatoria, contraseña incorrecta, archivo manipulado, cambio de
  contraseña).
- Prueba en dispositivo real: la hace el dueño en su tablet; aquí no hay
  tablet ni tarjeta SD.

## Queda a criterio de quien construya

Estructura de paquetes, diseño visual concreto, iconos, tamaños de
segmento, detalles de la interfaz de pestañas.

## Decisión pendiente

La clave de firma del APK: (a) guardarla en este repositorio privado
—simple, cualquier sesión futura puede generar actualizaciones—, o
(b) que el dueño la guarde aparte. Recomiendo (a) por ser una app
personal en repo privado.
