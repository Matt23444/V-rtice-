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
