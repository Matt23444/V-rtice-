# Traspaso de contexto – Vórtice 2 (2026-12-14)

Para continuar en un chat nuevo: pega "Continúa Vórtice 2, lee docs/HANDOFF.md y docs/V2.md en la rama v2 del repo Matt23444/V-rtice-".

## Usuario
Español neutro (sin modismos argentinos). Motorola g04s Android 14, netbook Windows 10 (Celeron N3060, 4 GB). Descarga las compilaciones desde GitHub Actions → Artifacts desde el teléfono. Cuenta GitHub: Matt23444.

## Decisiones
- App nueva "Vórtice 2" (com.vortice.app2), rama `v2`, minSdk 26 (Android 8+), diseño oscuro minimalista que sigue el tema del sistema.
- Prioridad: equilibrio fluidez / diseño / funciones. PC con las mismas funciones que Android (sin editor salvo que lo pida).
- Grabación: pausa, cuenta atrás, temporizador, galería, dibujar en pantalla, captura + acceso rápido (tile).
- Editor de video: recortar, extraer audio, añadir audio/música, capas de imagen y texto, filtros básicos, velocidad, algunas animaciones (Media3).
- Transmisión: modo H.264 ligero (/live fMP4 + MSE en el visor), YouTube también en PC (ffmpeg), calidad adaptable, QR para el enlace. IP oculta por defecto.
- Contrato técnico completo: docs/V2.md

## Estado
- HECHO e integrado en v2: base, REC, UI, STREAM y WIN. CI verde en Android y Windows; falta probar en el teléfono y la netbook.
- PENDIENTE: pruebas reales del usuario y corregir lo que falle. Windows: el directo de YouTube no mezcla el micrófono.
- El visor usa MSE en modo «segments» (no «sequence» como dice V2.md), para mantener el audio sincronizado.
- Hacer las áreas de una en una (en paralelo se agota el límite de uso).
- Commits: terminar con "Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>".

## Cambio de nombre e icono (2026-12-15)
- La app ahora se llama **Nébula** (antes Vórtice). Icono nuevo: galaxia de tres brazos con punto de grabación.
- El icono sale de `tools/make_icon.py` (Android: res/drawable/ic_launcher_*; Windows: windows/app.ico y windows/IconGeometry.cs). Para cambiarlo, editar el script y ejecutarlo.
- Se conservaron a propósito: el id del paquete (com.vortice.app2), la carpeta Movies/Pictures «Vortice», los archivos «Vortice_*», `%AppData%\Vortice` y el espacio de nombres C#. Así no se pierden videos, ajustes ni actualizaciones.
- El ejecutable de Windows es ahora Nebula.exe y los artifacts se llaman Nebula-apk y Nebula-Windows.

## Editor de video nuevo (2026-12-16)
Sustituye al editor de un solo clip. Archivos en `app/src/main/java/com/example/screenrec/`:
- `Project.kt`: modelo (Clip, Layer, Track, Project) con JSON; deshacer = instantáneas JSON; borrador en `filesDir/editor_draft.json`.
- `TimelineView.kt`: línea de tiempo con marca fija al centro, zoom con pellizco, tiradores de recorte, reordenar con pulsación larga, ajuste magnético.
- `EditorStage.kt`: lienzo con proporción elegida, video (ExoPlayer + TextureView), capas con gestos (arrastrar, pellizcar, esquina).
- `EditorFx.kt`: filtros/ajustes (una sola ColorMatrix), fundidos, dibujo de capas (`OverlayArt`, igual en vista previa y exportación), `GainProcessor`, WAV de silencio para desplazar audio.
- `EditorExport.kt`: arma la `Composition` (varios fragmentos, velocidad, giro, `Presentation`, filtro, fundidos, capas, pistas de audio, bitrate), foto→clip, fotograma→PNG.
- `EditorActivity.kt`, `EditorUi.kt`: interfaz y paneles.
Notas: Media3 1.3.1 no tiene `EditedMediaItemSequence.Builder`/`addGap` (por eso el WAV de silencio). Sin probar en dispositivo: sentido de giro/espejo en la exportación, mezcla de audio con distintos formatos, fotos como clip, vista previa de música (MediaPlayer). Pendiente posible: fotogramas clave, croma, estabilización, subtítulos automáticos, curvas de velocidad.

## Mapa del código (graphify)
`graphify-out/GRAPH_REPORT.md` y `graph.json` describen el código (1402 nodos, 66 comunidades). Consultar: `graphify query "..."`, `graphify explain "X"`, `graphify callers X`. Regenerar tras cambios: `graphify update .` (sin LLM; instalar con `uv tool install graphifyy`).

## Enviar a Discord (2026-12-23, solo Android)
`Discord.kt`: webhook guardado en `cfg` (`dc_hook`, nunca se muestra ni se registra), límite elegible (10 MB–1 GB), `post()` multipart con `allowed_mentions` vacío, `DiscordFlow` (confirmación manual → reducir con Transformer si pesa más que el límite → subir). Entrada: galería → menú del archivo → «Enviar a Discord». Ajustes → Discord: enlace, límite y mensaje de prueba. Sin probar con un servidor real. Pendiente: pasar videos a la PC y todo lo de Windows (el usuario solo tiene Android por ahora).

## Funciones inspiradas en Concat (Android, 2026-12-25)
Referencia: github.com/jub0t/Concat (AGPL-3.0). **No se copió código**: solo ideas; todo reescrito.
- Subtítulos automáticos (`Captions.kt`): Vosk offline, modelos pequeños (es/en/pt/fr/de) descargados una vez; sin verificación de checksum. Precisión menor que Whisper.
- Limpieza de voz (`VoiceClean.kt`): reducción de ruido espectral + parejar volumen. Solo al exportar. No separa voz y música.
- Fotogramas clave (posición/tamaño/giro/opacidad), animaciones en bucle, grano, barras de cine, 10 filtros nuevos.
- Sin probar en dispositivo real. Pendiente: curvas de velocidad, congelar fotograma, quitar fondo.
