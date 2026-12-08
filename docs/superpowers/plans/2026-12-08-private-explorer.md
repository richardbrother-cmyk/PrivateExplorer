# PrivateExplorer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Navegador Android con bloqueo por contraseña y bóveda de descargas cifrada, ubicable en memoria interna o tarjeta SD.

**Architecture:** App Kotlin de un solo módulo (`app`). Núcleo sin dependencias de Android (`crypto`, `vault` sobre una interfaz `VaultStorage`) probado en JVM; encima, actividades clásicas (bloqueo, navegador, bóveda, visores, ajustes) y un servicio de descargas en primer plano.

**Tech Stack:** Kotlin, AGP, AndroidX + Material 3, Tink (`AesGcmHkdfStreaming`), Media3 ExoPlayer, OkHttp, JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-08-private-explorer-design.md`

## Global Constraints

- `applicationId` / paquete: `com.privateexplorer.app`; `minSdk 26`; `compileSdk`/`targetSdk 35`.
- Interfaz en español; `FLAG_SECURE` en todas las actividades.
- Ningún archivo de la bóveda se escribe en claro en disco, salvo "Exportar".
- PBKDF2-HMAC-SHA256, 310 000 iteraciones, sal de 16 bytes; clave maestra de 32 bytes.
- Contraseña mínima: 6 caracteres. No se guarda historial de navegación.
- Notificaciones de descarga sin nombre de archivo.

## Ajustes al spec decididos al planificar

- Los metadatos van en un archivo lateral cifrado `<id>.pxm` junto a los datos `<id>.pxe` (renombrar no obliga a recifrar un video entero). El `id` se usa como dato asociado (AAD) de ambos.
- Miniaturas solo en memoria (sin caché en disco).

## Review Focus

1. La SD se retira o la carpeta SAF deja de ser accesible con la app abierta → la app no se cae; muestra la bóveda interna y un aviso.
2. Descarga interrumpida (red caída, app cerrada) → no queda un archivo parcial visible en la bóveda; se limpia el `.pxe` huérfano.
3. Archivo de bóveda truncado o manipulado → error legible al abrirlo, sin caída ni datos basura.
4. La app pasa a segundo plano durante una descarga → la interfaz se bloquea pero la descarga termina; la clave se borra al acabar.
5. Nombres de archivo raros del servidor (vacíos, con `/`, muy largos, sin extensión) → se guardan con un nombre saneado y tipo MIME razonable.

---

## File Structure

```
app/src/main/java/com/privateexplorer/app/
  crypto/VaultHeader.kt        cabecera: PBKDF2 + envoltura AES-GCM de la clave maestra
  crypto/FileCrypto.kt         flujos Tink (cifrar, descifrar, canal con acceso aleatorio), blobs pequeños
  storage/VaultStorage.kt      interfaz + FileVaultStorage
  storage/SafVaultStorage.kt   implementación sobre DocumentsContract
  vault/VaultEntry.kt          metadatos (JSON)
  vault/Vault.kt               operaciones de una bóveda desbloqueada
  vault/VaultManager.kt        sesión: crear/desbloquear/bloquear, interna + SD, preferencias
  util/FileNames.kt            saneado de nombres, deducción de MIME
  ui/BaseActivity.kt           FLAG_SECURE + redirección a bloqueo
  ui/LockActivity.kt           crear contraseña / desbloquear
  browser/BrowserActivity.kt, TabManager.kt, Bookmarks.kt
  download/Downloader.kt, DownloadService.kt, DownloadsActivity.kt
  vaultui/VaultActivity.kt, Thumbnails.kt
  viewer/ImageViewerActivity.kt, ZoomImageView.kt, MediaViewerActivity.kt,
         VaultDataSource.kt, PdfViewerActivity.kt, VaultProxy.kt
  settings/SettingsActivity.kt
app/src/test/java/com/privateexplorer/app/   pruebas JVM
```

## Interfaces del núcleo

```kotlin
object VaultHeader {
  fun create(password: CharArray, masterKey: ByteArray, iterations: Int = 310_000): ByteArray
  fun open(header: ByteArray, password: CharArray): ByteArray   // throws WrongPasswordException / CorruptVaultException
}
class FileCrypto(masterKey: ByteArray) {
  fun encryptingStream(out: OutputStream, aad: ByteArray): OutputStream
  fun decryptingStream(input: InputStream, aad: ByteArray): InputStream
  fun seekableChannel(ch: SeekableByteChannel, aad: ByteArray): SeekableByteChannel
  fun plaintextSize(ciphertextSize: Long): Long
  fun sealBlob(plain: ByteArray, aad: ByteArray): ByteArray
  fun openBlob(sealed: ByteArray, aad: ByteArray): ByteArray
}
interface VaultStorage {
  fun list(): List<String>; fun exists(name: String): Boolean; fun size(name: String): Long
  fun openOutput(name: String): OutputStream; fun openInput(name: String): InputStream
  fun openChannel(name: String): SeekableByteChannel
  fun delete(name: String): Boolean; fun isAvailable(): Boolean; fun freeSpace(): Long
}
class Vault(val location: Location, val storage: VaultStorage, masterKey: ByteArray) {
  fun entries(): List<VaultEntry>
  fun newFile(name: String, mime: String, sourceUrl: String?): PendingFile  // .stream, commit(), abort()
  fun open(e: VaultEntry): InputStream; fun channel(e: VaultEntry): SeekableByteChannel
  fun rename(e: VaultEntry, newName: String): VaultEntry; fun delete(e: VaultEntry)
  fun cleanOrphans()
}
```

---

### Task 1: Proyecto y compilación vacía
- [ ] Gradle (settings, build, wrapper), manifiesto, tema, firma con `keystore/release.jks`.
- [ ] `./gradlew assembleRelease` produce un APK firmado.

### Task 2: Cripto (TDD, JVM)
- [ ] Pruebas `VaultHeaderTest`: ida y vuelta; contraseña incorrecta → `WrongPasswordException`; cabecera truncada/alterada → `CorruptVaultException`.
- [ ] Pruebas `FileCryptoTest`: ida y vuelta de 0 B, 1 B y 5 MB; lectura aleatoria coincide con el original; bit alterado → `IOException`; AAD distinto → falla; truncado → falla; `plaintextSize` exacto.
- [ ] Implementar y pasar.

### Task 3: Almacenamiento y bóveda (TDD, JVM)
- [ ] Pruebas `VaultTest` sobre `FileVaultStorage` en carpeta temporal: alta + listado; `abort()` no deja rastro; `.pxe` sin `.pxm` se limpia con `cleanOrphans()`; renombrar; eliminar; los nombres en disco no contienen el nombre original; mover entre dos bóvedas con claves distintas.
- [ ] Pruebas `FileNamesTest` (Review Focus 5).
- [ ] Implementar `VaultStorage`, `FileVaultStorage`, `Vault`, `VaultEntry`, `FileNames`.

### Task 4: Sesión y bloqueo
- [ ] `VaultManager`: crear/desbloquear/bloquear, cambio de contraseña, carpeta SD, espera creciente tras fallos.
- [ ] `SafVaultStorage`, `BaseActivity`, `LockActivity`, bloqueo al pasar a segundo plano (diferido si hay descargas).

### Task 5: Navegador
- [ ] `BrowserActivity` con pestañas, barra, progreso, menú, pulsación larga, pantalla completa, marcadores cifrados.

### Task 6: Descargas
- [ ] `Downloader` (OkHttp → `PendingFile`), `DownloadService`, `DownloadsActivity`, permiso de notificaciones.

### Task 7: Bóveda y visores
- [ ] `VaultActivity` (cuadrícula, búsqueda, acciones, importar/exportar/mover), visores de imagen, video/audio y PDF.

### Task 8: Ajustes y entrega
- [ ] `SettingsActivity`; lint + pruebas + `assembleRelease`; README; entregar APK.
